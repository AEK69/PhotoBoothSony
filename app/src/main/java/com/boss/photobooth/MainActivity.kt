package com.boss.photobooth

import android.Manifest
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.gms.auth.api.identity.Identity
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity(), BoothLog.Listener {

    private lateinit var status: TextView
    private lateinit var addresses: TextView
    private lateinit var btnServer: Button
    private lateinit var lastPhoto: ImageView
    private lateinit var logView: TextView
    private lateinit var folderInput: EditText
    private lateinit var scriptInput: EditText
    private lateinit var ftpUser: EditText
    private lateinit var ftpPass: EditText
    private lateinit var ftpPort: EditText
    private lateinit var maxEdge: EditText
    private lateinit var thumbLandscape: ImageView
    private lateinit var thumbPortrait: ImageView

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
    private val updateTicker = object : Runnable {
        override fun run() {
            AppUpdater.check(this@MainActivity)
            logView.postDelayed(this, 60_000)
        }
    }
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        startServer()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // Android 15 วาดแอปเต็มจอ ต้องเว้นที่ให้แถบสถานะ แถบนำทาง และคีย์บอร์ด
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        status = findViewById(R.id.status)
        addresses = findViewById(R.id.addresses)
        btnServer = findViewById(R.id.btnServer)
        lastPhoto = findViewById(R.id.lastPhoto)
        logView = findViewById(R.id.log)
        folderInput = findViewById(R.id.folderInput)
        scriptInput = findViewById(R.id.scriptInput)
        ftpUser = findViewById(R.id.ftpUser)
        ftpPass = findViewById(R.id.ftpPass)
        ftpPort = findViewById(R.id.ftpPort)
        maxEdge = findViewById(R.id.maxEdge)
        thumbLandscape = findViewById(R.id.thumbLandscape)
        thumbPortrait = findViewById(R.id.thumbPortrait)

        folderInput.setText(Prefs.folderId(this))
        scriptInput.setText(Prefs.scriptUrl(this))
        findViewById<TextView>(R.id.appVersion).text = "แอปเวอร์ชัน ${BuildConfig.VERSION_NAME} (อัปเดตอัตโนมัติ)"
        ftpUser.setText(Prefs.ftpUser(this))
        ftpPass.setText(Prefs.ftpPass(this))
        ftpPort.setText(Prefs.ftpPort(this).toString())
        maxEdge.setText(Prefs.maxEdge(this).toString())

        setupFilters()

        findViewById<Button>(R.id.btnLandscape).setOnClickListener { pickLandscape.launch(arrayOf("image/png")) }
        findViewById<Button>(R.id.btnPortrait).setOnClickListener { pickPortrait.launch(arrayOf("image/png")) }
        findViewById<Button>(R.id.btnGoogle).setOnClickListener { connectGoogle() }
        findViewById<Button>(R.id.btnFolder).setOnClickListener { saveAndTestFolder() }
        btnServer.setOnClickListener {
            if (FtpService.running) {
                stopService(Intent(this, FtpService::class.java))
                btnServer.postDelayed({ refreshStatus(); AppUpdater.check(this) }, 1000)
            } else {
                saveFtpSettings()
                if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                else startServer()
            }
        }
        refreshFrames()
    }

    override fun onResume() {
        super.onResume()
        BoothLog.addListener(this)
        logView.text = BoothLog.history().joinToString("\n")
        refreshStatus()
        logView.removeCallbacks(updateTicker)
        logView.post(updateTicker)
    }

    override fun onPause() {
        logView.removeCallbacks(updateTicker)
        BoothLog.removeListener(this)
        super.onPause()
    }

    override fun onLog(line: String) {
        logView.text = BoothLog.history().take(40).joinToString("\n")
        refreshStatus()
    }

    override fun onPhoto(file: File) {
        thread {
            val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
            val bmp = BitmapFactory.decodeFile(file.absolutePath, opts)
            runOnUiThread { lastPhoto.setImageBitmap(bmp) }
        }
    }

    private fun setupFilters() {
        val group = findViewById<RadioGroup>(R.id.filterGroup)
        val current = Prefs.filter(this)
        PhotoFilter.values().forEach { f ->
            val rb = RadioButton(this).apply {
                id = android.view.View.generateViewId()
                text = f.label
                isChecked = f == current
                setOnClickListener { Prefs.setFilter(this@MainActivity, f); BoothLog.log("เปลี่ยนฟิลเตอร์เป็น ${f.label}") }
            }
            group.addView(rb)
        }
    }

    private fun startServer() {
        ContextCompat.startForegroundService(this, Intent(this, FtpService::class.java))
        btnServer.postDelayed({ refreshStatus() }, 500)
    }

    private fun saveFtpSettings() {
        val port = ftpPort.text.toString().toIntOrNull()?.takeIf { it in 1025..65535 } ?: 2121
        Prefs.setFtp(this, ftpUser.text.toString().trim().ifEmpty { "sony" }, ftpPass.text.toString().ifEmpty { "booth1234" }, port)
        Prefs.setMaxEdge(this, maxEdge.text.toString().toIntOrNull()?.coerceAtLeast(0) ?: 0)
    }

    private fun refreshStatus() {
        val on = FtpService.running
        status.text = if (on) "🟢 กำลังรอรูปจากกล้อง" else "⚪ ยังไม่ได้เปิดรับรูป"
        btnServer.text = if (on) "หยุดรับรูป" else "เริ่มรับรูปจากกล้อง"
        val ips = localIpv4()
        addresses.text = if (ips.isEmpty()) "ยังไม่มีเครือข่าย: เปิดฮอตสปอต หรือ USB tethering ก่อน"
        else "ใส่ในกล้อง → Host: " + ips.joinToString("  หรือ  ") { "${it.second} (${it.first})" } +
                "\nพอร์ต ${Prefs.ftpPort(this)}  ผู้ใช้ ${Prefs.ftpUser(this)}  รหัส ${Prefs.ftpPass(this)}  Passive: เปิด"
    }

    /** IP ของมือถือในแต่ละเครือข่าย เช่น ฮอตสปอต (ap0/wlan) หรือ USB tethering (rndis/ncm) */
    private fun localIpv4(): List<Pair<String, String>> = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.name.startsWith("rmnet") && !it.name.startsWith("dummy") }
            .flatMap { ni ->
                ni.inetAddresses.toList().filterIsInstance<Inet4Address>().map { ni.name to (it.hostAddress ?: "") }
            }
    } catch (e: Exception) { emptyList() }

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
        thread {
            try {
                val name = if (script.isNotEmpty()) ScriptUpload.ping(script, id)
                else DriveApi.folderName(DriveApi.token(this), id)
                val via = if (script.isNotEmpty()) " (ผ่าน Apps Script)" else ""
                BoothLog.log("✅ เจอโฟลเดอร์ \"$name\" รูปจะอัปขึ้นที่นี่$via")
            } catch (e: DriveApi.NeedsUserConsent) {
                BoothLog.log("ยังไม่ได้เชื่อมต่อบัญชี: กดปุ่มเชื่อมต่อบัญชี Google Drive ก่อน หรือใช้ลิงก์ Apps Script")
            } catch (e: Exception) {
                BoothLog.log("เข้าโฟลเดอร์ไม่ได้: ${DriveApi.explain(e)}")
            }
        }
    }
}
