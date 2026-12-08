package com.boss.photobooth

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** รายการรูปล่าสุดที่ใส่กรอบแล้ว พร้อมลิงก์ Drive (ถ้าอัปเสร็จ) เก็บไว้ในเครื่อง */
object PhotoStore {
    data class Entry(val path: String, val time: Long, val url: String?)

    private const val MAX = 60
    private val list = mutableListOf<Entry>()
    private var loaded = false

    private fun file(c: Context) = File(c.applicationContext.filesDir, "photos.json")

    private fun ensure(c: Context) {
        if (loaded) return
        loaded = true
        runCatching {
            val arr = JSONArray(file(c).readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val e = Entry(o.getString("path"), o.getLong("time"), o.optString("url").ifBlank { null })
                if (File(e.path).exists()) list.add(e)
            }
        }
    }

    private fun save(c: Context) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("path", it.path).put("time", it.time).put("url", it.url ?: "")) }
        runCatching { file(c).writeText(arr.toString()) }
    }

    /** ใหม่สุดอยู่ก่อน */
    fun all(c: Context): List<Entry> = synchronized(this) { ensure(c); list.toList() }

    fun find(c: Context, path: String): Entry? = all(c).firstOrNull { it.path == path }

    fun add(c: Context, f: File) = synchronized(this) {
        ensure(c)
        list.removeAll { it.path == f.absolutePath }
        list.add(0, Entry(f.absolutePath, System.currentTimeMillis(), null))
        while (list.size > MAX) list.removeAt(list.size - 1)
        save(c)
    }

    fun setUrl(c: Context, path: String, url: String) = synchronized(this) {
        ensure(c)
        val i = list.indexOfFirst { it.path == path }
        if (i >= 0) { list[i] = list[i].copy(url = url); save(c) }
    }
}
