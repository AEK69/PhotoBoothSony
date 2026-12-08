package com.boss.photobooth

import android.util.Base64
import android.util.Base64OutputStream
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * อัปโหลดผ่าน Google Apps Script Web App (ไฟล์ google_apps_script/Code.gs)
 * ไม่ต้องตั้งค่า OAuth / SHA-1 ใน Google Cloud
 */
object ScriptUpload {

    class ScriptError(msg: String) : IOException(msg)

    fun isScriptUrl(s: String) = s.trim().startsWith("https://script.google.com/")

    /** ทดสอบว่าเข้าโฟลเดอร์ได้ คืนชื่อโฟลเดอร์ */
    fun ping(scriptUrl: String, folderId: String): String {
        val body = JSONObject().put("action", "ping").put("folderId", folderId).toString().toByteArray()
        val res = post(scriptUrl, body.size.toLong()) { it.write(body) }
        return res.optString("folder")
    }

    /** อัปโหลดแล้วคืน file id ใน Drive */
    fun upload(scriptUrl: String, file: File, folderId: String): String {
        val head = JSONObject().put("action", "upload").put("folderId", folderId)
            .put("name", file.name).put("mimeType", "image/jpeg").toString()
        // ต่อท้าย JSON ด้วยฟิลด์ data แบบ base64 โดยไม่ต้องโหลดทั้งไฟล์ลงหน่วยความจำ
        val prefix = (head.dropLast(1) + ",\"data\":\"").toByteArray()
        val suffix = "\"}".toByteArray()
        val b64Len = 4L * ((file.length() + 2) / 3)
        val res = post(scriptUrl, prefix.size + b64Len + suffix.size) { os ->
            os.write(prefix)
            val enc = Base64OutputStream(NonClosing(os), Base64.NO_WRAP)
            file.inputStream().use { it.copyTo(enc, 64 * 1024) }
            enc.close()
            os.write(suffix)
        }
        return res.optString("id")
    }

    private fun post(scriptUrl: String, length: Long, write: (java.io.OutputStream) -> Unit): JSONObject {
        val c = URL(scriptUrl.trim()).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.instanceFollowRedirects = false
        c.connectTimeout = 20000
        c.readTimeout = 180000
        c.setRequestProperty("Content-Type", "application/json")
        c.setFixedLengthStreamingMode(length)
        c.outputStream.use(write)
        var code = c.responseCode
        var text: String
        if (code in 300..399) {
            // Apps Script ตอบผลกลับผ่านการ redirect ไปอีกลิงก์
            val loc = c.getHeaderField("Location") ?: throw ScriptError("Apps Script ไม่ส่งลิงก์ผลลัพธ์กลับมา")
            c.disconnect()
            val g = URL(loc).openConnection() as HttpURLConnection
            g.connectTimeout = 20000; g.readTimeout = 60000
            code = g.responseCode
            text = (if (code in 200..299) g.inputStream else g.errorStream)?.bufferedReader()?.readText() ?: ""
            g.disconnect()
        } else {
            text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
            c.disconnect()
        }
        if (code !in 200..299) throw IOException("HTTP $code")
        val json = try { JSONObject(text) } catch (e: Exception) {
            throw ScriptError("Apps Script ตอบกลับไม่ถูกต้อง ตรวจว่า Deploy เป็น Web app และตั้ง Who has access = Anyone แล้ว")
        }
        if (!json.optBoolean("ok")) throw ScriptError("Apps Script: " + json.optString("error"))
        return json
    }

    private class NonClosing(private val os: java.io.OutputStream) : java.io.FilterOutputStream(os) {
        override fun write(b: ByteArray, off: Int, len: Int) = os.write(b, off, len)
        override fun close() = flush()
    }
}
