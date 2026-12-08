package com.boss.photobooth

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.gms.auth.api.identity.Identity
import java.io.File
import kotlin.concurrent.thread

/** หน้าตั้งค่า: Google Drive, กรอบรูป, FTP และบันทึกการทำงาน */
class SettingsActivity : AppCompatActivity(), BoothLog.Listener {

    private lateinit var scriptInput: EditText
    private lateinit var folderInput: EditText
    private lateinit var ftpUser: EditText
    private lateinit var ftpPass: EditText
    private lateinit var ftpPort: EditText
    private lateinit var maxEdge: EditText
    private lateinit var thumbLandscape: ImageView
    private lateinit var thumbPortrait: ImageView
    private lateinit var addresses: TextView
    private lateinit var driveState: TextView
    private lateinit var logView: TextView

    private val pickLandscape = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { saveFrame(it, landscape = true) }
    }
    private val pickPortrait = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { saveFrame(it, landscape = false) }
    }
    private val googleConsent = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        try {
            Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(res.data)
            BoothLog.log("✅ เชื่อมต่อ Google Drive แล้ว")
        } catch (e: Exception) {
            BoothLog.log("เชื่อมต่อ Google ไม่สำเร็จ: ${DriveApi.explain(e)}")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        scriptInput = findViewById(R.id.scriptInput)
        folderInput = findViewById(R.id.folderInput)
        ftpUser = findViewById(R.id.ftpUser)
        ftpPass = findViewById(R.id.ftpPass)
        ftpPort = findViewById(R.id.ftpPort)
        maxEdge = findViewById(R.id.maxEdge)
        thumbLandscape = findViewById(R.id.thumbLandscape)
        thumbPortrait = findViewById(R.id.thumbPortrait)
        addresses = findViewById(R.id.addresses)
        driveState = findViewById(R.id.driveState)
        logView = findViewById(R.id.log)

        scriptInput.setText(Prefs.scriptUrl(this))
        folderInput.setText(Prefs.folderId(this))
        ftpUser.setText(Prefs.ftpUser(this))
        ftpPass.setText(Prefs.ftpPass(this))
        ftpPort.setText(Prefs.ftpPort(this).toString())
        maxEdge.setText(Prefs.maxEdge(this).toString())
        findViewById<TextView>(R.id.appVersion).text = "Photo Booth Sony เวอร์ชัน ${BuildConfig.VERSION_NAME} · อัปเดตอัตโนมัติ"

        findViewById<android.view.View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<android.view.View>(R.id.btnLandscape).setOnClickListener { pickLandscape.launch(arrayOf("image/png")) }
        findViewById<android.view.View>(R.id.btnPortrait).setOnClickListener { pickPortrait.launch(arrayOf("image/png")) }
        findViewById<android.view.View>(R.id.btnGoogle).setOnClickListener { connectGoogle() }
        findViewById<android.view.View>(R.id.btnFolder).setOnClickListener { saveAndTestFolder() }
        findViewById<android.view.View>(R.id.btnHelp).setOnClickListener {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/AEK69/PhotoBoothSony#readme")))
            }
        }
        refreshFrames()
        refreshDriveState()
    }

    override fun onResume() {
        super.onResume()
        BoothLog.addListener(this)
        logView.text = BoothLog.history().take(60).joinToString("\n")
        refreshAddresses()
    }

    override fun onPause() {
        BoothLog.removeListener(this)
        saveFtpSettings()
        super.onPause()
    }

    override fun onLog(line: String) {
        logView.text = BoothLog.history().take(60).joinToString("\n")
        refreshDriveState()
    }

    override fun onPhoto(file: File) {}

    private fun refreshAddresses() {
        val ips = Net.localIpv4()
        addresses.text = if (ips.isEmpty()) "ยังไม่มีเครือข่าย: เปิดฮอตสปอต หรือ USB tethering ก่อน"
        else "Host: " + ips.joinToString("  หรือ  ") { "${it.second} (${it.first})" } +
                "\nพอร์ต ${Prefs.ftpPort(this)} · ผู้ใช้ ${Prefs.ftpUser(this)} · รหัส ${Prefs.ftpPass(this)}"
    }

    private fun refreshDriveState() {
        val script = Prefs.scriptUrl(this).isNotBlank()
        val folder = Prefs.folderId(this).isNotBlank()
        driveState.text = when {
            script && folder -> "✅ พร้อมอัปผ่าน Apps Script (รูปจะได้ QR ให้แขกสแกน)"
            folder -> "ใส่โฟลเดอร์แล้ว · แนะนำให้ใส่ลิงก์ Apps Script ด้วย"
            else -> "ใส่ลิงก์ Apps Script และลิงก์โฟลเดอร์ แล้วกดบันทึกและทดสอบ"
        }
    }

    private fun saveFtpSettings() {
        val port = ftpPort.text.toString().toIntOrNull()?.takeIf { it in 1025..65535 } ?: 2121
        Prefs.setFtp(this, ftpUser.text.toString().trim().ifEmpty { "sony" }, ftpPass.text.toString().ifEmpty { "booth1234" }, port)
        Prefs.setMaxEdge(this, maxEdge.text.toString().toIntOrNull()?.coerceAtLeast(0) ?: 0)
    }

    private fun saveFrame(uri: Uri, landscape: Boolean) {
        try {
            val dest = FrameProcessor.frameFile(this, landscape)
            contentResolver.openInputStream(uri)!!.use { input -> dest.outputStream().use { input.copyTo(it) } }
            BoothLog.log("บันทึกกรอบ${if (landscape) "แนวนอน" else "แนวตั้ง"}แล้ว")
            refreshFrames()
        } catch (e: Exception) {
            BoothLog.log("บันทึกกรอบไม่ได้: ${e.message}")
        }
    }

    private fun refreshFrames() {
        listOf(true to thumbLandscape, false to thumbPortrait).forEach { (land, view) ->
            val f = FrameProcessor.frameFile(this, land)
            if (f.exists()) {
                val o = BitmapFactory.Options().apply { inSampleSize = 8 }
                view.setImageBitmap(BitmapFactory.decodeFile(f.absolutePath, o))
            }
        }
    }

    private fun connectGoogle() {
        Identity.getAuthorizationClient(this).authorize(DriveApi.authRequest())
            .addOnSuccessListener { r ->
                val pi = r.pendingIntent
                if (r.hasResolution() && pi != null) {
                    googleConsent.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                } else {
                    BoothLog.log("✅ เชื่อมต่อ Google Drive แล้ว")
                }
            }
            .addOnFailureListener { BoothLog.log("เชื่อมต่อ Google ไม่สำเร็จ: ${DriveApi.explain(it)}") }
    }

    private fun saveAndTestFolder() {
        val script = scriptInput.text.toString().trim()
        if (script.isNotEmpty() && !ScriptUpload.isScriptUrl(script)) {
            BoothLog.log("ลิงก์ Apps Script ต้องขึ้นต้นด้วย https://script.google.com/ และลงท้ายด้วย /exec")
            return
        }
        Prefs.setScriptUrl(this, script)
        val id = Prefs.parseFolderId(folderInput.text.toString())
        if (id.isBlank()) { BoothLog.log("ยังไม่ได้ใส่ลิงก์โฟลเดอร์"); return }
        Prefs.setFolderId(this, id)
        folderInput.setText(id)
        refreshDriveState()
        BoothLog.log("กำลังทดสอบการเชื่อมต่อ…")
        thread {
            try {
                val name = if (script.isNotEmpty()) ScriptUpload.ping(script, id)
                else DriveApi.folderName(DriveApi.token(this), id)
                Prefs.setFolderName(this, name)
                val via = if (script.isNotEmpty()) " (ผ่าน Apps Script)" else ""
                BoothLog.log("✅ เจอโฟลเดอร์ \"$name\" รูปจะอัปขึ้นที่นี่$via")
            } catch (e: DriveApi.NeedsUserConsent) {
                BoothLog.log("ยังไม่ได้เชื่อมต่อบัญชี: ใส่ลิงก์ Apps Script หรือกดเชื่อมต่อบัญชี Google")
            } catch (e: Exception) {
                BoothLog.log("เข้าโฟลเดอร์ไม่ได้: ${DriveApi.explain(e)}")
            }
        }
    }
}
