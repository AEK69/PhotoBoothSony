package com.boss.photobooth

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

/** ส่งข้อความสถานะและรูปล่าสุดไปแสดงบนหน้าจอ */
object BoothLog {
    interface Listener {
        fun onLog(line: String)
        fun onPhoto(file: File)
        fun onUploaded(file: File, url: String) {}
        /** สถานะเน็ต / คิวอัปโหลดเปลี่ยน */
        fun onNet() {}
        /** ข้อความแจ้งเตือนสำคัญ (เช่น เน็ตหลุด) แสดงเป็นแถบบนหน้าจอ */
        fun onAlert(msg: String) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun addListener(l: Listener) = listeners.add(l)
    fun removeListener(l: Listener) = listeners.remove(l)

    fun history(): List<String> = synchronized(lines) { lines.toList() }

    fun log(msg: String) {
        val line = "${fmt.format(Date())}  $msg"
        Log.i("PhotoBooth", msg)
        synchronized(lines) {
            lines.addFirst(line)
            while (lines.size > 100) lines.removeLast()
        }
        main.post { listeners.forEach { it.onLog(line) } }
    }

    fun uploaded(file: File, url: String) {
        main.post { listeners.forEach { it.onUploaded(file, url) } }
    }

    fun net() {
        main.post { listeners.forEach { it.onNet() } }
    }

    fun alert(msg: String) {
        main.post { listeners.forEach { it.onAlert(msg) } }
    }

    fun photo(file: File) {
        main.post { listeners.forEach { it.onPhoto(file) } }
    }
}
