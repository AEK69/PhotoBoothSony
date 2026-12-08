/**
 * Photo Booth Sony → Google Drive (ไม่ต้องตั้งค่า Google Cloud)
 *
 * วิธีติดตั้ง (ทำครั้งเดียว):
 * 1. เข้า https://script.google.com ด้วยบัญชี Google ที่เป็นเจ้าของโฟลเดอร์ → New project
 * 2. ลบโค้ดเดิมทั้งหมด แล้ววางไฟล์นี้ลงไป กด Save
 * 3. Deploy → New deployment → เลือกประเภท Web app
 *      Execute as: Me
 *      Who has access: Anyone
 *    กด Deploy แล้วกดอนุญาตสิทธิ์ (Advanced → Go to ... (unsafe) → Allow)
 * 4. คัดลอก Web app URL (ลงท้ายด้วย /exec) ไปวางในแอป ช่อง "ลิงก์ Apps Script"
 *
 * ถ้าแก้โค้ดนี้ภายหลัง ให้ Deploy → Manage deployments → แก้ไข → Version: New version
 */

function doPost(e) {
  try {
    var req = JSON.parse(e.postData.contents);
    var folder = DriveApp.getFolderById(req.folderId);
    if (req.action === 'ping') {
      return json({ ok: true, folder: folder.getName() });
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

function json(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj)).setMimeType(ContentService.MimeType.JSON);
}
