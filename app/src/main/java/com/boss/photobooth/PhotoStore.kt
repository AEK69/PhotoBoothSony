package com.boss.photobooth

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** รายการรูปที่ใส่กรอบแล้ว พร้อมลิงก์ Drive / คอม (ถ้าอัปเสร็จ) เก็บไว้ในเครื่อง */
object PhotoStore {
    data class Entry(val path: String, val time: Long, val url: String?, val pcUrl: String? = null, val queued: Boolean = false) {
        val file get() = File(path)
        /** ชื่อสั้นใช้ในลิงก์หน้าเว็บ เช่น 20261208_101500_DSC01234 */
        val id: String get() = file.nameWithoutExtension
        val thumb: File get() = thumbOf(file)
    }

    private const val MAX = 300
    private val list = mutableListOf<Entry>()
    private var loaded = false

    fun thumbOf(f: File) = File(File(f.parentFile, "thumbs"), f.name)

    private fun file(c: Context) = File(c.applicationContext.filesDir, "photos.json")

    private fun ensure(c: Context) {
        if (loaded) return
        loaded = true
        runCatching {
            val arr = JSONArray(file(c).readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val e = Entry(
                    o.getString("path"), o.getLong("time"),
                    o.optString("url").ifBlank { null }, o.optString("pcUrl").ifBlank { null },
                    o.optBoolean("queued")
                )
                if (File(e.path).exists()) list.add(e)
            }
        }
    }

    private fun save(c: Context) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("path", it.path).put("time", it.time).put("url", it.url ?: "").put("pcUrl", it.pcUrl ?: "").put("queued", it.queued))
        }
        runCatching { file(c).writeText(arr.toString()) }
    }

    /** ใหม่สุดอยู่ก่อน */
    fun all(c: Context): List<Entry> = synchronized(this) {
        ensure(c)
        // ไฟล์ถูกลบไปแล้ว (เช่น ลบจากตัวจัดการไฟล์) → เอาออกจากรายการทันที
        if (list.removeAll { !File(it.path).exists() }) save(c)
        list.toList()
    }

    /** ลบรูปออกจากแอป (ไฟล์ที่ใส่กรอบ + รูปย่อ) · รูปบน Drive / คอม ไม่ถูกลบ */
    fun delete(c: Context, paths: Collection<String>) = synchronized(this) {
        ensure(c)
        for (p in paths) {
            val f = File(p)
            thumbOf(f).delete()
            f.delete()
        }
        list.removeAll { it.path in paths }
        save(c)
    }

    fun find(c: Context, path: String): Entry? = all(c).firstOrNull { it.path == path }

    fun byId(c: Context, id: String): Entry? = all(c).firstOrNull { it.id == id }

    fun add(c: Context, f: File) = synchronized(this) {
        ensure(c)
        list.removeAll { it.path == f.absolutePath }
        list.add(0, Entry(f.absolutePath, System.currentTimeMillis(), null))
        while (list.size > MAX) list.removeAt(list.size - 1)
        save(c)
    }

    /** รูปถูกแต่งใหม่: ล้างสถานะอัปโหลด ให้อัปใหม่ได้ */
    fun resetUpload(c: Context, path: String) = update(c, path) { it.copy(url = null, queued = false) }

    fun setUrl(c: Context, path: String, url: String) = update(c, path) { it.copy(url = url, queued = false) }

    /** ตั้งว่ารูปนี้อยู่ในคิวอัปขึ้น Drive */
    fun setQueued(c: Context, path: String, v: Boolean) = update(c, path) { it.copy(queued = v) }

    fun setPcUrl(c: Context, path: String, url: String) = update(c, path) { it.copy(pcUrl = url) }

    private fun update(c: Context, path: String, f: (Entry) -> Entry) = synchronized(this) {
        ensure(c)
        val i = list.indexOfFirst { it.path == path }
        if (i >= 0) { list[i] = f(list[i]); save(c) }
    }
}
