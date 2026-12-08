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

    fun setFtp(c: Context, user: String, pass: String, port: Int) =
        sp(c).edit().putString("ftpUser", user).putString("ftpPass", pass).putInt("ftpPort", port).apply()

    /** ขนาดด้านยาวสุดของรูปที่อัปโหลด (พิกเซล) 0 = ขนาดเต็มจากกล้อง */
    fun maxEdge(c: Context): Int = sp(c).getInt("maxEdge", 0)
    fun setMaxEdge(c: Context, v: Int) = sp(c).edit().putInt("maxEdge", v).apply()

    fun filter(c: Context): PhotoFilter =
        runCatching { PhotoFilter.valueOf(sp(c).getString("filter", "NONE")!!) }.getOrDefault(PhotoFilter.NONE)
    fun setFilter(c: Context, f: PhotoFilter) = sp(c).edit().putString("filter", f.name).apply()

    /** ดึง ID โฟลเดอร์จากลิงก์ Google Drive หรือรับ ID ตรง ๆ */
    fun parseFolderId(input: String): String {
        val s = input.trim()
        Regex("folders/([A-Za-z0-9_-]+)").find(s)?.let { return it.groupValues[1] }
        Regex("[?&]id=([A-Za-z0-9_-]+)").find(s)?.let { return it.groupValues[1] }
        return s
    }
}
