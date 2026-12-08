package com.boss.photobooth

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** ส่งรูปไปเก็บที่คอม Windows ที่เปิดโปรแกรม PhotoBoothPC (ไฟล์ pc/photobooth_pc.py) ผ่าน Wi‑Fi วงเดียวกัน */
object PcUpload {
    const val PORT = 8787

    /** "192.168.1.10" → "192.168.1.10:8787" */
    fun normalize(input: String): String {
        val s = input.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
        if (s.isEmpty()) return ""
        return if (s.contains(':')) s else "$s:$PORT"
    }

    /** คืนชื่อคอม ถ้าไม่ใช่โปรแกรม PhotoBoothPC จะ throw */
    fun ping(addr: String, timeout: Int = 3000): String {
        val c = URL("http://$addr/ping").openConnection() as HttpURLConnection
        c.connectTimeout = timeout; c.readTimeout = timeout
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            val j = JSONObject(c.inputStream.bufferedReader().readText())
            if (j.optString("app") != "PhotoBoothPC") throw IOException("not PhotoBoothPC")
            return j.optString("name").ifBlank { addr }
        } finally { c.disconnect() }
    }

    /** ส่งรูป (และรูปย่อ) คืนลิงก์หน้ารูปบนคอม สำหรับทำ QR */
    fun upload(addr: String, file: File): String {
        val thumb = PhotoStore.thumbOf(file)
        if (thumb.exists()) runCatching { send(addr, thumb, file.name, "thumb") }
        val res = send(addr, file, file.name, "photo")
        return res.optString("url")
    }

    private fun send(addr: String, f: File, name: String, kind: String): JSONObject {
        val q = "name=" + URLEncoder.encode(name, "UTF-8") + "&kind=" + kind
        val c = URL("http://$addr/upload?$q").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 8000
        c.readTimeout = 60000
        c.setRequestProperty("Content-Type", "image/jpeg")
        c.setFixedLengthStreamingMode(f.length())
        try {
            c.outputStream.use { os -> f.inputStream().use { it.copyTo(os, 256 * 1024) } }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
            if (code !in 200..299) throw IOException("HTTP $code")
            val j = runCatching { JSONObject(text) }.getOrNull() ?: throw IOException("bad reply")
            if (!j.optBoolean("ok")) throw IOException(j.optString("error"))
            return j
        } finally { c.disconnect() }
    }

    /** หาคอมในเครือข่ายเดียวกัน (สแกนทุกเครื่องในวง /24 ของมือถือ) คืน ที่อยู่ to ชื่อคอม */
    fun scan(): Pair<String, String>? {
        val prefixes = NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.name.startsWith("rmnet") }
            .flatMap { ni -> ni.interfaceAddresses.filter { it.address is Inet4Address } }
            .map { it.address.hostAddress!!.substringBeforeLast('.') to it.address.hostAddress!! }
            .distinct()
        if (prefixes.isEmpty()) return null
        val pool = Executors.newFixedThreadPool(48)
        try {
            val tasks = prefixes.flatMap { (pre, self) ->
                (1..254).map { "$pre.$it" }.filter { it != self }.map { ip ->
                    Callable {
                        try {
                            Socket().use { it.connect(InetSocketAddress(ip, PORT), 400) }
                            val a = "$ip:$PORT"
                            a to ping(a, 1500)
                        } catch (e: Exception) { null }
                    }
                }
            }
            return pool.invokeAll(tasks, 30, TimeUnit.SECONDS)
                .firstNotNullOfOrNull { f -> runCatching { f.get() }.getOrNull() }
        } finally { pool.shutdownNow() }
    }
}
