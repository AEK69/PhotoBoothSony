package com.boss.photobooth

import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

/** ล็อกอิน Google และอัปโหลดไฟล์ขึ้น Google Drive ผ่าน Drive API v3 */
object DriveApi {
    private const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive"

    class NeedsUserConsent : Exception("ต้องกดเชื่อมต่อ Google Drive ในแอปใหม่")

    fun authRequest(): AuthorizationRequest =
        AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(DRIVE_SCOPE))).build()

    /** แปลงข้อผิดพลาดของ Google ให้อ่านรู้เรื่องว่าต้องแก้ตรงไหน */
    fun explain(e: Throwable): String {
        val api = (e as? ApiException) ?: (e.cause as? ApiException)
        return when (api?.statusCode) {
            10 -> "ตั้งค่า Google Cloud ไม่ครบ (DEVELOPER_ERROR): ต้องสร้าง OAuth client แบบ Android ที่ package com.boss.photobooth และ SHA-1 ตาม README " +
                    "หรือใช้วิธีลิงก์ Apps Script แทน (ง่ายกว่า ไม่ต้องตั้ง Google Cloud)"
            7 -> "ไม่มีอินเทอร์เน็ต"
            8 -> if (api?.message?.contains("UNREGISTERED_ON_API_CONSOLE") == true)
                "แอปยังไม่ได้ลงทะเบียนใน Google Cloud (UNREGISTERED_ON_API_CONSOLE) ให้ใช้วิธีลิงก์ Apps Script แทน"
            else "รหัส 8: ${api?.message}"
            16, 12501 -> "ยกเลิกการเชื่อมต่อ"
            null -> e.message ?: e.toString()
            else -> "รหัส ${api?.statusCode}: ${api?.message}"
        }
    }

    /** ขอ token แบบรอผล ใช้ใน background thread เท่านั้น */
    fun token(ctx: Context): String {
        val result = Tasks.await(Identity.getAuthorizationClient(ctx).authorize(authRequest()), 30, TimeUnit.SECONDS)
        if (result.hasResolution()) throw NeedsUserConsent()
        return result.accessToken ?: throw IOException("ไม่ได้รับ token")
    }

    /** คืนชื่อโฟลเดอร์ ถ้าเข้าถึงไม่ได้จะ throw */
    fun folderName(token: String, folderId: String): String {
        val url = URL("https://www.googleapis.com/drive/v3/files/${URLEncoder.encode(folderId, "UTF-8")}?fields=name,mimeType&supportsAllDrives=true")
        val c = url.openConnection() as HttpURLConnection
        c.setRequestProperty("Authorization", "Bearer $token")
        c.connectTimeout = 15000; c.readTimeout = 15000
        val code = c.responseCode
        if (code != 200) throw IOException("HTTP $code: ${c.errorStream?.bufferedReader()?.readText()?.take(200)}")
        val json = JSONObject(c.inputStream.bufferedReader().readText())
        return json.optString("name")
    }

    fun viewUrl(fileId: String) = "https://drive.google.com/file/d/$fileId/view"

    /** ให้ทุกคนที่มีลิงก์เปิดดูไฟล์ได้ (สำหรับ QR) */
    fun makePublic(token: String, fileId: String) {
        val c = URL("https://www.googleapis.com/drive/v3/files/$fileId/permissions?supportsAllDrives=true")
            .openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 15000; c.readTimeout = 15000
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write("{\"role\":\"reader\",\"type\":\"anyone\"}".toByteArray()) }
        c.responseCode
        c.disconnect()
    }

    /** อัปโหลดไฟล์ คืน HTTP status code และ file id */
    fun upload(token: String, file: File, folderId: String): Pair<Int, String?> {
        val boundary = "booth" + UUID.randomUUID().toString().replace("-", "")
        val meta = JSONObject().put("name", file.name).put("parents", org.json.JSONArray().put(folderId)).toString()
        val head = ("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n" +
                "--$boundary\r\nContent-Type: image/jpeg\r\n\r\n").toByteArray(Charsets.UTF_8)
        val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)

        val c = URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&supportsAllDrives=true&fields=id")
            .openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 20000
        c.readTimeout = 120000
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
        c.setFixedLengthStreamingMode(head.size + file.length() + tail.size)
        c.outputStream.use { os ->
            os.write(head)
            file.inputStream().use { it.copyTo(os, 64 * 1024) }
            os.write(tail)
        }
        val code = c.responseCode
        var id: String? = null
        if (code !in 200..299) {
            BoothLog.log("Drive ตอบกลับ $code: ${c.errorStream?.bufferedReader()?.readText()?.take(200)}")
        } else {
            id = runCatching { JSONObject(c.inputStream.bufferedReader().readText()).optString("id") }.getOrNull()
        }
        c.disconnect()
        return code to id
    }
}
