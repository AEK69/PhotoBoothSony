package com.boss.photobooth

import android.content.Context

/**
 * ลบรูปออกจากแอป เมื่อรูปนั้นถูกลบออกจากโฟลเดอร์ Google Drive แล้ว
 * (ต้องหายจาก Drive 2 ครั้งติดกันห่างกันอย่างน้อย 30 วิ กันลบรูปที่เพิ่งอัปขึ้น)
 */
object DriveSync {
    private val missingSince = HashMap<String, Long>()
    @Volatile private var lastRun = 0L

    private fun driveId(url: String?) = url?.let { Regex("/d/([A-Za-z0-9_-]+)").find(it)?.groupValues?.get(1) }

    /** คืนจำนวนรูปที่ลบออกจากแอป */
    @Synchronized
    fun run(c: Context, minGapMs: Long = 0): Int {
        val now = System.currentTimeMillis()
        if (now - lastRun < minGapMs) return 0
        val script = Prefs.scriptUrl(c)
        val folder = Prefs.folderId(c)
        if (script.isBlank() || folder.isBlank() || !Prefs.scriptGallery(c)) return 0
        lastRun = now
        val ids = ScriptUpload.driveIds(script, folder) ?: return 0
        val gone = ArrayList<String>()
        val seen = HashSet<String>()
        for (e in PhotoStore.all(c)) {
            val id = driveId(e.url) ?: continue
            seen.add(id)
            if (id in ids) { missingSince.remove(id); continue }
            val first = missingSince.getOrPut(id) { now }
            if (now - first >= 30_000) gone.add(e.path)
        }
        missingSince.keys.retainAll(seen)
        if (gone.isNotEmpty()) {
            PhotoStore.delete(c, gone)
            BoothLog.log(App.s(R.string.log_drive_removed, gone.size))
        }
        return gone.size
    }
}
