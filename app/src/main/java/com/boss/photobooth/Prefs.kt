package com.boss.photobooth

import android.content.Context
import android.content.SharedPreferences

/** ค่าตั้งต่าง ๆ ของแอป เก็บในเครื่อง */
object Prefs {
    private fun sp(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences("booth", Context.MODE_PRIVATE)

    fun folderId(c: Context): String = sp(c).getString("folderId", "") ?: ""
    fun setFolderId(c: Context, v: String) {
        if (v != folderId(c)) sp(c).edit().putString("folderName", "").apply()
        sp(c).edit().putString("folderId", v).apply()
    }

    /** ชื่อโฟลเดอร์ที่ได้จากการทดสอบล่าสุด ใช้แสดงในหน้าบูธ */
    fun folderName(c: Context): String = sp(c).getString("folderName", "") ?: ""
    fun setFolderName(c: Context, v: String) = sp(c).edit().putString("folderName", v).apply()

    /** ลิงก์ Google Apps Script Web App ถ้าตั้งไว้จะอัปผ่านทางนี้แทนการล็อกอิน Google */
    fun scriptUrl(c: Context): String = sp(c).getString("scriptUrl", "") ?: ""
    fun setScriptUrl(c: Context, v: String) = sp(c).edit().putString("scriptUrl", v).apply()

    fun ftpUser(c: Context): String = sp(c).getString("ftpUser", "sony") ?: "sony"
    fun ftpPass(c: Context): String = sp(c).getString("ftpPass", "booth1234") ?: "booth1234"
    fun ftpPort(c: Context): Int = sp(c).getInt("ftpPort", 2121)
    /** IP ของมือถือครั้งล่าสุดที่กล้องเชื่อมสำเร็จ (ใช้เตือนเมื่อ IP เปลี่ยน) */
    fun camIp(c: Context): String = sp(c).getString("camIp", "") ?: ""
    fun setCamIp(c: Context, ip: String) = sp(c).edit().putString("camIp", ip).apply()

    fun setFtp(c: Context, user: String, pass: String, port: Int) =
        sp(c).edit().putString("ftpUser", user).putString("ftpPass", pass).putInt("ftpPort", port).apply()

    /** ขนาดด้านยาวสุดของรูป (พิกเซล) 0 = ขนาดเต็มจากกล้อง · ค่าเริ่มต้น 3000 อัปไวและยังคมชัด */
    fun maxEdge(c: Context): Int = sp(c).getInt("edge", 3000)
    fun setMaxEdge(c: Context, v: Int) = sp(c).edit().putInt("edge", v).apply()

    /** ภาษาแอป: "lo" ลาว, "th" ไทย */
    fun lang(c: Context): String = sp(c).getString("lang", "") ?: ""
    fun setLang(c: Context, v: String) = sp(c).edit().putString("lang", v).apply()

    // ---------- ที่เก็บรูป ----------
    fun saveGallery(c: Context) = sp(c).getBoolean("saveGallery", true)
    fun setSaveGallery(c: Context, v: Boolean) = sp(c).edit().putBoolean("saveGallery", v).apply()

    fun useDrive(c: Context) = sp(c).getBoolean("useDrive", true)
    fun setUseDrive(c: Context, v: Boolean) = sp(c).edit().putBoolean("useDrive", v).apply()

    /** ค้นหารูปด้วยใบหน้า (แขกถ่ายเซลฟี่ในหน้าเว็บ / ช่างภาพในหน้าคลังรูป) */
    fun faceSearch(c: Context) = sp(c).getBoolean("faceSearch", true)
    fun setFaceSearch(c: Context, v: Boolean) = sp(c).edit().putBoolean("faceSearch", v).apply()

    /** อัปขึ้น Drive อัตโนมัติทุกรูป (ปิด = ช่างภาพเลือกรูปเองในหน้าคลังรูป) */
    fun driveAuto(c: Context) = sp(c).getBoolean("driveAuto", true)
    fun setDriveAuto(c: Context, v: Boolean) = sp(c).edit().putBoolean("driveAuto", v).apply()

    /** อัปขึ้น Drive ได้จริงหรือไม่ (เปิดใช้ + ใส่โฟลเดอร์แล้ว) */
    fun driveReady(c: Context) = useDrive(c) && folderId(c).isNotBlank()

    fun usePc(c: Context) = sp(c).getBoolean("usePc", false)
    fun setUsePc(c: Context, v: Boolean) = sp(c).edit().putBoolean("usePc", v).apply()

    /** ที่อยู่คอม เช่น 192.168.1.10:8787 */
    fun pcAddr(c: Context): String = sp(c).getString("pcAddr", "") ?: ""
    fun setPcAddr(c: Context, v: String) = sp(c).edit().putString("pcAddr", v).apply()
    fun pcName(c: Context): String = sp(c).getString("pcName", "") ?: ""
    fun setPcName(c: Context, v: String) = sp(c).edit().putString("pcName", v).apply()
    fun pcReady(c: Context) = usePc(c) && pcAddr(c).isNotBlank()

    /** QR ใช้ลิงก์: auto / drive / local */
    fun qrMode(c: Context): String = sp(c).getString("qrMode", "auto") ?: "auto"
    fun setQrMode(c: Context, v: String) = sp(c).edit().putString("qrMode", v).apply()

    /** สคริปต์ที่ Deploy อยู่มีหน้าแกลเลอรีสำหรับแขกแล้วหรือยัง (แอปเช็กเองเป็นระยะ) */
    fun scriptGallery(c: Context) = sp(c).getBoolean("scriptGallery", false)
    fun setScriptGallery(c: Context, v: Boolean) = sp(c).edit().putBoolean("scriptGallery", v).apply()

    fun wifiSsid(c: Context): String = sp(c).getString("wifiSsid", "") ?: ""
    fun wifiPass(c: Context): String = sp(c).getString("wifiPass", "") ?: ""
    fun setWifi(c: Context, ssid: String, pass: String) =
        sp(c).edit().putString("wifiSsid", ssid).putString("wifiPass", pass).apply()

    fun filter(c: Context): PhotoFilter =
        runCatching { PhotoFilter.valueOf(sp(c).getString("filter", "NONE")!!) }.getOrDefault(PhotoFilter.NONE)
    fun setFilter(c: Context, f: PhotoFilter) = sp(c).edit().putString("filter", f.name).apply()

    /** ค่าแต่งรูปเริ่มต้นที่ใส่ให้ทุกรูปที่ถ่ายเข้ามา (ตั้งจากหน้าแต่งรูป) */
    fun defaultAdjust(c: Context): FrameProcessor.Adjust = sp(c).run {
        FrameProcessor.Adjust(
            brightness = getInt("defBright", 0), contrast = getInt("defContrast", 0),
            saturation = getInt("defSat", 0), warmth = getInt("defWarm", 0),
            smooth = getInt("defSmooth", 0), whiten = getInt("defWhiten", 0), slimArms = getInt("defSlim", 0),
        )
    }
    fun setDefaultAdjust(c: Context, a: FrameProcessor.Adjust) = sp(c).edit()
        .putInt("defBright", a.brightness).putInt("defContrast", a.contrast)
        .putInt("defSat", a.saturation).putInt("defWarm", a.warmth)
        .putInt("defSmooth", a.smooth).putInt("defWhiten", a.whiten).putInt("defSlim", a.slimArms).apply()

    /** ดึง ID โฟลเดอร์จากลิงก์ Google Drive หรือรับ ID ตรง ๆ */
    fun parseFolderId(input: String): String {
        val s = input.trim()
        Regex("folders/([A-Za-z0-9_-]+)").find(s)?.let { return it.groupValues[1] }
        Regex("[?&]id=([A-Za-z0-9_-]+)").find(s)?.let { return it.groupValues[1] }
        return s
    }
}
