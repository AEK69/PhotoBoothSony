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
        val body = JSONObject().put("action", "ping").put("folderId", folderId)
            .put("lang", Prefs.lang(App.ctx).ifEmpty { "lo" }).toString().toByteArray()
        val res = post(scriptUrl, body.size.toLong()) { it.write(body) }
        return res.optString("folder")
    }

    /** ลบรูปเก่าใน Drive (ตอนแต่งรูปแล้วอัปใหม่) · สคริปต์ยอมลบเฉพาะรูปในโฟลเดอร์ที่อัปไม่เกิน 2 วัน */
    fun trash(scriptUrl: String, folderId: String, id: String) {
        val body = JSONObject().put("action", "trash").put("folderId", folderId).put("id", id).toString().toByteArray()
        post(scriptUrl, body.size.toLong()) { it.write(body) }
    }

    /** สคริปต์เวอร์ชันใหม่มีหน้าแกลเลอรีให้แขกเปิดจากทุกเครือข่าย (?action=info → gallery:true) */
    fun supportsGallery(scriptUrl: String): Boolean {
        val c = URL(scriptUrl.trim() + "?action=info").openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 20000
        try {
            if (c.responseCode != 200) return false
            return runCatching { JSONObject(c.inputStream.bufferedReader().readText()).optBoolean("gallery") }.getOrDefault(false)
        } finally { c.disconnect() }
    }

    /** รายชื่อ file id ของรูปที่ยังอยู่ในโฟลเดอร์ Drive จริง (null = เช็กไม่ได้) */
    fun driveIds(scriptUrl: String, folderId: String): Set<String>? {
        val c = URL(scriptUrl.trim() + "?action=list").openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000
        try {
            if (c.responseCode != 200) return null
            val o = JSONObject(c.inputStream.bufferedReader().readText())
            if (!o.optBoolean("ok") || o.optString("folder") != folderId) return null
            val arr = o.optJSONArray("items") ?: return null
            return (0 until arr.length()).map { arr.getJSONObject(it).getString("id") }.toSet()
        } catch (_: Exception) {
            return null
        } finally { c.disconnect() }
    }

    /** สคริปต์เวอร์ชันเก่าไม่มีโหมดอัปเร็ว จำไว้จะได้ไม่ต้องลองซ้ำทุกรูป */
    @Volatile private var fastUnsupportedUntil = 0L

    /** อัปโหลดแล้วคืน file id ใน Drive · ลองโหมดเร็วก่อน (ส่งไฟล์ตรงเข้า Drive) ถ้าไม่ได้ใช้วิธี base64 */
    fun upload(scriptUrl: String, file: File, folderId: String): String {
        if (System.currentTimeMillis() > fastUnsupportedUntil) {
            try {
                return uploadFast(scriptUrl, file, folderId)
            } catch (e: ScriptError) {
                // สคริปต์ยังไม่รองรับ (ยังไม่ได้ Deploy เวอร์ชันใหม่) → ใช้วิธีเดิม ลองโหมดเร็วอีกครั้งใน 10 นาที
                android.util.Log.w("PhotoBooth", "fast upload unavailable: ${e.message}")
                fastUnsupportedUntil = System.currentTimeMillis() + 10 * 60_000
            }
        }
        return uploadBase64(scriptUrl, file, folderId)
    }

    private fun uploadFast(scriptUrl: String, file: File, folderId: String): String {
        val req = JSONObject().put("action", "session").put("folderId", folderId)
            .put("name", file.name).put("mimeType", "image/jpeg").toString().toByteArray()
        val uploadUrl = post(scriptUrl, req.size.toLong()) { it.write(req) }.optString("uploadUrl")
        if (uploadUrl.isBlank()) throw ScriptError("no uploadUrl")
        val t0 = System.currentTimeMillis()
        val c = URL(uploadUrl).openConnection() as HttpURLConnection
        c.requestMethod = "PUT"
        c.doOutput = true
        c.connectTimeout = 20000
        c.readTimeout = 180000
        c.setRequestProperty("Content-Type", "image/jpeg")
        c.setFixedLengthStreamingMode(file.length())
        c.outputStream.use { os -> file.inputStream().use { it.copyTo(os, 256 * 1024) } }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
        c.disconnect()
        if (code !in 200..299) throw IOException("Drive HTTP $code")
        NetMonitor.reportUpload(file.length(), System.currentTimeMillis() - t0)
        val id = runCatching { JSONObject(text).optString("id") }.getOrDefault("")
        val share = JSONObject().put("action", "share").put("folderId", folderId).put("id", id).toString().toByteArray()
        runCatching { post(scriptUrl, share.size.toLong()) { it.write(share) } }
        return id
    }

    private fun uploadBase64(scriptUrl: String, file: File, folderId: String): String {
        val t0 = System.currentTimeMillis()
        val head = JSONObject().put("action", "upload").put("folderId", folderId)
            .put("name", file.name).put("mimeType", "image/jpeg").toString()
        // ต่อท้าย JSON ด้วยฟิลด์ data แบบ base64 โดยไม่ต้องโหลดทั้งไฟล์ลงหน่วยความจำ
        val prefix = (head.dropLast(1) + ",\"data\":\"").toByteArray()
        val suffix = "\"}".toByteArray()
        val b64Len = 4L * ((file.length() + 2) / 3)
        val res = post(scriptUrl, prefix.size + b64Len + suffix.size) { os ->
            os.write(prefix)
            val enc = Base64OutputStream(NonClosing(os), Base64.NO_WRAP)
            file.inputStream().use { it.copyTo(enc, 256 * 1024) }
            enc.close()
            os.write(suffix)
        }
        NetMonitor.reportUpload(file.length(), System.currentTimeMillis() - t0)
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
            val loc = c.getHeaderField("Location") ?: throw ScriptError(App.s(R.string.err_script_no_location))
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
            throw ScriptError(App.s(R.string.err_script_bad))
        }
        if (!json.optBoolean("ok")) throw ScriptError("Apps Script: " + json.optString("error"))
        return json
    }

    private class NonClosing(private val os: java.io.OutputStream) : java.io.FilterOutputStream(os) {
        override fun write(b: ByteArray, off: Int, len: Int) = os.write(b, off, len)
        override fun close() = flush()
    }
}
