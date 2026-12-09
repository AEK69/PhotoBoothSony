/**
 * Photo Booth Sony → Google Drive (ไม่ต้องตั้งค่า Google Cloud)
 *
 * วิธีติดตั้ง (ทำครั้งเดียว):
 * 1. เข้า https://script.google.com ด้วยบัญชี Google ที่เป็นเจ้าของโฟลเดอร์ → New project
 * 2. ลบโค้ดเดิมทั้งหมด แล้ววางไฟล์นี้ลงไป กด Save
 * 3. เลือกฟังก์ชัน authorize ด้านบน แล้วกด Run → อนุญาตสิทธิ์ (Advanced → Go to ... (unsafe) → Allow)
 * 4. Deploy → New deployment → เลือกประเภท Web app
 *      Execute as: Me
 *      Who has access: Anyone
 * 5. คัดลอก Web app URL (ลงท้ายด้วย /exec) ไปวางในแอป ช่อง "ลิงก์ Apps Script"
 *
 * ถ้าแก้โค้ดนี้ภายหลัง: กด Run authorize อีกครั้ง แล้ว Deploy → Manage deployments → ✏️ → Version: New version → Deploy
 * (ลิงก์ /exec เดิมใช้ได้ต่อ)
 *
 * โหมดอัปเร็ว: แอปขอ "ลิงก์อัปโหลด" จากสคริปต์ (action=session) แล้วส่งไฟล์ตรงเข้า Google Drive
 * โดยไม่ต้องแปลงเป็น base64 ผ่านสคริปต์ เร็วกว่าเดิมมาก ถ้าสคริปต์เวอร์ชันเก่า แอปจะใช้วิธีเดิมให้เอง
 */

function doPost(e) {
  try {
    var req = JSON.parse(e.postData.contents);
    var folder = DriveApp.getFolderById(req.folderId);
    remember(req.folderId, req.lang);
    if (req.action === 'ping') {
      return json({ ok: true, folder: folder.getName(), fast: true });
    }
    if (req.action === 'session') {
      // สร้างลิงก์อัปโหลดแบบ resumable ให้แอปส่งไฟล์ตรงเข้า Drive
      var res = UrlFetchApp.fetch(
        'https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&supportsAllDrives=true&fields=id', {
          method: 'post',
          contentType: 'application/json; charset=UTF-8',
          headers: {
            Authorization: 'Bearer ' + ScriptApp.getOAuthToken(),
            'X-Upload-Content-Type': req.mimeType || 'image/jpeg'
          },
          payload: JSON.stringify({ name: req.name, parents: [req.folderId] }),
          muteHttpExceptions: true
        });
      var h = res.getAllHeaders();
      var loc = h['Location'] || h['location'];
      if (res.getResponseCode() !== 200 || !loc) {
        return json({ ok: false, error: 'session ' + res.getResponseCode() + ' ' + res.getContentText().slice(0, 200) });
      }
      return json({ ok: true, uploadUrl: loc });
    }
    if (req.action === 'trash') {
      // ลบรูปเก่าที่ถูกแต่งใหม่ (เฉพาะรูปในโฟลเดอร์นี้ ที่อัปไม่เกิน 2 วัน)
      var t = DriveApp.getFileById(req.id), inF = false, ps = t.getParents();
      while (ps.hasNext()) if (ps.next().getId() === folder.getId()) inF = true;
      var young = (new Date().getTime() - t.getDateCreated().getTime()) < 48 * 3600 * 1000;
      if (!inF || !young) return json({ ok: false, error: 'not allowed' });
      t.setTrashed(true);
      CacheService.getScriptCache().remove('list');
      return json({ ok: true });
    }
    if (req.action === 'share') {
      // เปิดลิงก์ได้เฉพาะรูปที่เพิ่งอัปเข้าโฟลเดอร์นี้
      var f = DriveApp.getFileById(req.id);
      var inFolder = false, parents = f.getParents();
      while (parents.hasNext()) if (parents.next().getId() === folder.getId()) inFolder = true;
      var fresh = (new Date().getTime() - f.getDateCreated().getTime()) < 6 * 3600 * 1000;
      if (!inFolder || !fresh || f.getMimeType().indexOf('image/') !== 0) return json({ ok: false, error: 'not allowed' });
      f.setSharing(DriveApp.Access.ANYONE_WITH_LINK, DriveApp.Permission.VIEW);
      return json({ ok: true, id: f.getId() });
    }
    var bytes = Utilities.base64Decode(req.data);
    var blob = Utilities.newBlob(bytes, req.mimeType || 'image/jpeg', req.name);
    var file = folder.createFile(blob);
    // ให้ทุกคนที่มีลิงก์เปิดดูรูปได้ แขกจะสแกน QR แล้วดาวน์โหลดรูปได้ทันที
    try { file.setSharing(DriveApp.Access.ANYONE_WITH_LINK, DriveApp.Permission.VIEW); } catch (shareErr) {}
    return json({ ok: true, id: file.getId(), url: 'https://drive.google.com/file/d/' + file.getId() + '/view', folder: folder.getName() });
  } catch (err) {
    return json({ ok: false, error: String(err) });
  }
}

/** จำโฟลเดอร์ที่แอปอัปรูปเข้า (หน้าแกลเลอรีจะเปิดได้เฉพาะโฟลเดอร์นี้) */
function remember(folderId, lang) {
  var p = PropertiesService.getScriptProperties();
  if (folderId && p.getProperty('galleryFolder') !== folderId) p.setProperty('galleryFolder', folderId);
  if (lang && p.getProperty('lang') !== lang) p.setProperty('lang', lang);
}

/** รูปทั้งหมดในโฟลเดอร์ (ใหม่สุดก่อน) */
function listPhotos() {
  var fid = PropertiesService.getScriptProperties().getProperty('galleryFolder');
  if (!fid) return [];
  var cache = CacheService.getScriptCache();
  var hit = cache.get('list');
  if (hit) return JSON.parse(hit);
  var out = [], it = DriveApp.getFolderById(fid).getFiles();
  while (it.hasNext() && out.length < 1000) {
    var f = it.next();
    if (f.isTrashed() || f.getMimeType().indexOf('image/') !== 0) continue;
    out.push({ id: f.getId(), t: f.getDateCreated().getTime() });
  }
  out.sort(function (a, b) { return b.t - a.t; });
  try { cache.put('list', JSON.stringify(out), 15); } catch (e) {}
  return out;
}

var TEXT = {
  lo: { title: 'ຮູບຈາກ Photo Booth', count: '{n} ຮູບ', tap: 'ແຕະຮູບເພື່ອເລືອກ (ເລືອກໄດ້ຫຼາຍຮູບ)', sel: 'ເລືອກ {n} ຮູບ',
        all: 'ທັງໝົດ', open: 'ເປີດຮູບທີ່ເລືອກ', dl: '⬇ ບັນທຶກລົງເຄື່ອງ', back: '← ຮູບທັງໝົດ', empty: 'ຍັງບໍ່ມີຮູບ',
        hint: 'iPhone: ກົດຄ້າງທີ່ຮູບ → ບັນທຶກລົງໃນຮູບພາບ · Android: ກົດປຸ່ມ ບັນທຶກລົງເຄື່ອງ' },
  th: { title: 'รูปจาก Photo Booth', count: '{n} รูป', tap: 'แตะรูปเพื่อเลือก (เลือกได้หลายรูป)', sel: 'เลือก {n} รูป',
        all: 'ทั้งหมด', open: 'เปิดรูปที่เลือก', dl: '⬇ บันทึกลงเครื่อง', back: '← รูปทั้งหมด', empty: 'ยังไม่มีรูป',
        hint: 'iPhone: กดค้างที่รูป → บันทึกลงในรูปภาพ · Android: กดปุ่ม บันทึกลงเครื่อง' }
};

/**
 * หน้าแกลเลอรีสำหรับแขก เปิดได้จากทุกเครือข่าย (Wi‑Fi อื่น / เน็ตมือถือ)
 *   /exec            → รูปทั้งหมด แตะเลือกได้หลายรูป
 *   /exec?id=ID      → รูปเดียว พร้อมปุ่มบันทึก
 *   /exec?ids=A,B    → รูปที่เลือก
 *   /exec?action=info → ให้แอปเช็กว่าสคริปต์รองรับหน้าแกลเลอรี
 */
function doGet(e) {
  var p = (e && e.parameter) || {};
  if (p.action === 'info') return json({ ok: true, app: 'PhotoBoothSony', gallery: true });
  if (p.action === 'img') return json(photoData(p.id));
  if (p.action === 'list') return json({ ok: true, folder: PropertiesService.getScriptProperties().getProperty('galleryFolder'), items: listPhotos() });
  var lang = PropertiesService.getScriptProperties().getProperty('lang') || 'lo';
  var t = TEXT[lang] || TEXT.lo;
  var items = listPhotos();
  var want = (p.ids || p.id || '').split(',').filter(String);
  var known = {};
  items.forEach(function (x) { known[x.id] = true; });
  want = want.filter(function (id) { return known[id]; });
  var html = '<!doctype html><html><head><meta charset="utf-8"><style>' +
    'body{margin:0;background:#101114;color:#f2f2f2;font-family:"Noto Sans Lao","Phetsarath OT",system-ui,sans-serif}' +
    'header{padding:14px 16px;font-size:19px;font-weight:700}header small{display:block;font-size:13px;font-weight:400;color:#9aa0a6}' +
    'main{padding:0 8px 110px;max-width:1300px;margin:auto}' +
    '.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(110px,1fr));gap:6px}' +
    '@media(min-width:700px){.grid{grid-template-columns:repeat(auto-fill,minmax(170px,1fr))}}' +
    '.it{position:relative;aspect-ratio:1;border-radius:12px;overflow:hidden;background:#222;cursor:pointer}' +
    '.it img{width:100%;height:100%;object-fit:cover;display:block}' +
    '.it .ck{position:absolute;top:6px;left:6px;width:26px;height:26px;border-radius:50%;border:2px solid #fff;background:#0006;text-align:center;line-height:26px;font-weight:700}' +
    '.it.on{outline:4px solid #3ddc84;outline-offset:-4px}.it.on .ck{background:#3ddc84;border-color:#3ddc84;color:#06210f}' +
    '.bar{position:fixed;left:0;right:0;bottom:0;background:#1c1d22;padding:10px 12px;display:flex;gap:8px;align-items:center}' +
    '.bar .n{flex:1}.b{border:0;border-radius:14px;padding:14px 16px;font-size:16px;font-weight:700;background:#2a2c33;color:#f2f2f2;text-decoration:none;text-align:center;cursor:pointer;font-family:inherit;display:inline-block}' +
    '.b.go{background:#3ddc84;color:#06210f}.b:disabled{opacity:.4}' +
    '.one{display:flex;flex-direction:column;align-items:center;gap:10px;margin:8px 0 26px}.one img{max-width:100%;max-height:80vh;border-radius:12px}' +
    '.one .b{width:100%;max-width:420px;box-sizing:border-box}.hint{color:#9aa0a6;font-size:14px;text-align:center}' +
    '</style></head><body><div id="app"></div><script>' +
    'var T=' + JSON.stringify(t) + ',items=' + JSON.stringify(items) + ',want=' + JSON.stringify(want) + ';' +
    'var sel={},app=document.getElementById("app");' +
    'function th(id,w){return "https://lh3.googleusercontent.com/d/"+id+"=w"+w}' +
    'function dl(id){return "https://drive.google.com/uc?export=download&id="+id}' +
    'function n(){return Object.keys(sel).length}' +
    'function grid(){var h="<header>📷 "+T.title+" · "+T.count.replace("{n}",items.length)+"<small>"+T.tap+"</small></header><main>";' +
    ' if(!items.length)h+="<p class=hint>"+T.empty+"</p>";h+="<div class=grid>";' +
    ' items.forEach(function(x){h+="<div class=\'it"+(sel[x.id]?" on":"")+"\' data-id=\'"+x.id+"\'><img loading=lazy src=\'"+th(x.id,400)+"\'><span class=ck>✓</span></div>"});' +
    ' h+="</div></main><div class=bar><span class=n id=n></span><button class=b id=all>"+T.all+"</button><button class=\'b go\' id=op>"+T.open+"</button></div>";' +
    ' app.innerHTML=h;upd();' +
    ' Array.prototype.forEach.call(document.querySelectorAll(".it"),function(d){d.onclick=function(){var id=d.dataset.id;if(sel[id])delete sel[id];else sel[id]=1;d.classList.toggle("on");upd()}});' +
    ' document.getElementById("all").onclick=function(){var on=n()<items.length;sel={};if(on)items.forEach(function(x){sel[x.id]=1});grid()};' +
    ' document.getElementById("op").onclick=function(){show(Object.keys(sel))};}' +
    'function upd(){document.getElementById("n").textContent=T.sel.replace("{n}",n());document.getElementById("op").disabled=!n()}' +
    'function show(ids){var h="<header>📷 "+T.title+" · "+T.count.replace("{n}",ids.length)+"<small>"+T.hint+"</small></header><main>";' +
    ' ids.forEach(function(id){h+="<div class=one><img src=\'"+th(id,2400)+"\'><a class=\'b go\' target=\'_blank\' href=\'"+dl(id)+"\'>"+T.dl+"</a></div>"});' +
    ' h+="<div class=one><button class=b id=bk>"+T.back+"</button></div></main>";app.innerHTML=h;window.scrollTo(0,0);' +
    ' document.getElementById("bk").onclick=grid;}' +
    'if(want.length)show(want);else grid();' +
    '</script></body></html>';
  return HtmlService.createHtmlOutput(html).setTitle(t.title)
    .addMetaTag('viewport', 'width=device-width, initial-scale=1');
}

/** ไฟล์รูป (base64) ให้หน้าเว็บของแขกบันทึกลงเครื่องได้ทันที · เฉพาะรูปในโฟลเดอร์แกลเลอรี */
function photoData(id) {
  try {
    var fid = PropertiesService.getScriptProperties().getProperty('galleryFolder');
    var f = DriveApp.getFileById(id), ok = false, ps = f.getParents();
    while (ps.hasNext()) if (ps.next().getId() === fid) ok = true;
    if (!ok || f.isTrashed() || f.getMimeType().indexOf('image/') !== 0) return { ok: false, error: 'not found' };
    var b = f.getBlob();
    return { ok: true, name: f.getName(), mime: b.getContentType(), data: Utilities.base64Encode(b.getBytes()) };
  } catch (e) {
    return { ok: false, error: 'not found' };
  }
}

/** กด Run ฟังก์ชันนี้ครั้งเดียวเพื่อให้สิทธิ์ Drive + การเชื่อมต่อภายนอก (ใช้กับโหมดอัปเร็ว) */
function authorize() {
  DriveApp.getRootFolder().getName();
  UrlFetchApp.fetch('https://www.googleapis.com/drive/v3/about?fields=user', {
    headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() }, muteHttpExceptions: true
  });
}

function json(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj)).setMimeType(ContentService.MimeType.JSON);
}
