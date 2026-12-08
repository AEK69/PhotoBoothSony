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

function doGet() {
  return json({ ok: true, app: 'PhotoBoothSony' });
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
