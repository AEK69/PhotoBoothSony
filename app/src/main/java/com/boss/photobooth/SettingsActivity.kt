package com.boss.photobooth

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.materialswitch.MaterialSwitch
import java.io.File
import kotlin.concurrent.thread

/** หน้าตั้งค่า: ภาษา, ที่เก็บรูป/QR, Google Drive, คอม, กรอบรูป, ขนาดรูป, FTP และบันทึกการทำงาน */
class SettingsActivity : AppCompatActivity(), BoothLog.Listener {

    private lateinit var scriptInput: EditText
    private lateinit var folderInput: EditText
    private lateinit var pcInput: EditText
    private lateinit var wifiSsid: EditText
    private lateinit var wifiPass: EditText
    private lateinit var ftpUser: EditText
    private lateinit var ftpPass: EditText
    private lateinit var ftpPort: EditText
    private lateinit var thumbLandscape: ImageView
    private lateinit var thumbPortrait: ImageView
    private lateinit var addresses: TextView
    private lateinit var driveState: TextView
    private lateinit var pcState: TextView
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
            BoothLog.log(getString(R.string.log_google_connected))
        } catch (e: Exception) {
            BoothLog.log(getString(R.string.log_google_failed, DriveApi.explain(e)))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        val content = findViewById<View>(R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            // จอกว้าง (แท็บเล็ต / แนวนอน): จัดเนื้อหาไว้ตรงกลาง ไม่ให้ยืดเต็มจอ
            val maxW = resources.getDimensionPixelSize(R.dimen.settings_max)
            val avail = v.width - bars.left - bars.right
            val side = if (avail > maxW) (avail - maxW) / 2 else 0
            val pad = (16 * resources.displayMetrics.density).toInt()
            content.setPadding(pad + side, pad, pad + side, pad)
            insets
        }
        findViewById<View>(R.id.root).addOnLayoutChangeListener { v, l, _, r, _, oldL, _, oldR, _ ->
            if (r - l != oldR - oldL) ViewCompat.requestApplyInsets(v)
        }

        scriptInput = findViewById(R.id.scriptInput)
        folderInput = findViewById(R.id.folderInput)
        pcInput = findViewById(R.id.pcInput)
        wifiSsid = findViewById(R.id.wifiSsid)
        wifiPass = findViewById(R.id.wifiPass)
        ftpUser = findViewById(R.id.ftpUser)
        ftpPass = findViewById(R.id.ftpPass)
        ftpPort = findViewById(R.id.ftpPort)
        thumbLandscape = findViewById(R.id.thumbLandscape)
        thumbPortrait = findViewById(R.id.thumbPortrait)
        addresses = findViewById(R.id.addresses)
        driveState = findViewById(R.id.driveState)
        pcState = findViewById(R.id.pcState)
        logView = findViewById(R.id.log)

        scriptInput.setText(Prefs.scriptUrl(this))
        folderInput.setText(Prefs.folderId(this))
        pcInput.setText(Prefs.pcAddr(this))
        wifiSsid.setText(Prefs.wifiSsid(this))
        wifiPass.setText(Prefs.wifiPass(this))
        ftpUser.setText(Prefs.ftpUser(this))
        ftpPass.setText(Prefs.ftpPass(this))
        ftpPort.setText(Prefs.ftpPort(this).toString())
        findViewById<TextView>(R.id.appVersion).text = getString(R.string.app_version, BuildConfig.VERSION_NAME)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnLandscape).setOnClickListener { pickLandscape.launch(arrayOf("image/png")) }
        findViewById<View>(R.id.btnPortrait).setOnClickListener { pickPortrait.launch(arrayOf("image/png")) }
        findViewById<View>(R.id.btnFramePresets).setOnClickListener { showFramePresets() }
        findViewById<View>(R.id.btnGoogle).setOnClickListener { connectGoogle() }
        findViewById<View>(R.id.btnFolder).setOnClickListener { saveAndTestFolder() }
        findViewById<View>(R.id.btnPcFind).setOnClickListener { findPc() }
        findViewById<View>(R.id.btnPcTest).setOnClickListener { testPc(PcUpload.normalize(pcInput.text.toString())) }
        findViewById<View>(R.id.btnHelp).setOnClickListener {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/AEK69/PhotoBoothSony#readme")))
            }
        }

        setupLanguage()
        setupStorage()
        setupSize()
        refreshFrames()
        refreshDriveState()
        refreshPcState()
    }

    override fun onResume() {
        super.onResume()
        BoothLog.addListener(this)
        logView.text = BoothLog.history().take(60).joinToString("\n")
        refreshAddresses()
    }

    override fun onPause() {
        BoothLog.removeListener(this)
        saveTextSettings()
        super.onPause()
    }

    override fun onLog(line: String) {
        logView.text = BoothLog.history().take(60).joinToString("\n")
        refreshDriveState()
    }

    override fun onPhoto(file: File) {}

    // ---------- ภาษา ----------

    private fun setupLanguage() {
        val g = findViewById<MaterialButtonToggleGroup>(R.id.langGroup)
        g.check(if (Prefs.lang(this) == "th") R.id.btnLangTh else R.id.btnLangLo)
        g.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            val tag = if (id == R.id.btnLangTh) "th" else "lo"
            if (tag != Prefs.lang(this)) {
                saveTextSettings()
                App.setLanguage(this, tag) // หน้าจอจะโหลดใหม่เป็นภาษาที่เลือก
            }
        }
    }

    // ---------- ที่เก็บรูป / QR ----------

    private fun setupStorage() {
        val sg = findViewById<MaterialSwitch>(R.id.swGallery)
        val sd = findViewById<MaterialSwitch>(R.id.swDrive)
        val sp = findViewById<MaterialSwitch>(R.id.swPc)
        sg.isChecked = Prefs.saveGallery(this)
        sd.isChecked = Prefs.useDrive(this)
        sp.isChecked = Prefs.usePc(this)
        sg.setOnCheckedChangeListener { _, v -> Prefs.setSaveGallery(this, v) }
        sd.setOnCheckedChangeListener { _, v -> Prefs.setUseDrive(this, v); refreshDriveState() }
        sp.setOnCheckedChangeListener { _, v -> Prefs.setUsePc(this, v); refreshPcState() }
        val sa = findViewById<MaterialSwitch>(R.id.swDriveAuto)
        sa.isChecked = Prefs.driveAuto(this)
        sa.isEnabled = sd.isChecked
        sa.setOnCheckedChangeListener { _, v -> Prefs.setDriveAuto(this, v) }
        sd.setOnCheckedChangeListener { _, v -> Prefs.setUseDrive(this, v); sa.isEnabled = v; refreshDriveState() }

        val sf = findViewById<MaterialSwitch>(R.id.swFace)
        sf.isChecked = Prefs.faceSearch(this)
        sf.setOnCheckedChangeListener { _, v ->
            Prefs.setFaceSearch(this, v)
            if (v) FaceIndex.indexMissing() else FaceIndex.clear() // ปิด = ลบข้อมูลใบหน้าทั้งหมด
        }

        val g = findViewById<MaterialButtonToggleGroup>(R.id.qrModeGroup)
        g.check(when (Prefs.qrMode(this)) { "drive" -> R.id.qrDrive; "local" -> R.id.qrLocal; else -> R.id.qrAuto })
        g.addOnButtonCheckedListener { _, id, checked ->
            if (checked) Prefs.setQrMode(this, when (id) { R.id.qrDrive -> "drive"; R.id.qrLocal -> "local"; else -> "auto" })
        }
    }

    private fun setupSize() {
        val g = findViewById<MaterialButtonToggleGroup>(R.id.sizeGroup)
        val map = mapOf(R.id.sizeFull to 0, R.id.size4000 to 4000, R.id.size3000 to 3000, R.id.size2000 to 2000)
        val cur = Prefs.maxEdge(this)
        g.check(map.entries.firstOrNull { it.value == cur }?.key ?: R.id.size3000)
        g.addOnButtonCheckedListener { _, id, checked -> if (checked) map[id]?.let { Prefs.setMaxEdge(this, it) } }
    }

    private fun refreshAddresses() {
        val ips = Net.localIpv4()
        addresses.text = if (ips.isEmpty()) getString(R.string.addr_none)
        else getString(
            R.string.addr_fmt,
            ips.joinToString(getString(R.string.addr_or)) { "${it.second} (${it.first})" },
            Prefs.ftpPort(this), Prefs.ftpUser(this), Prefs.ftpPass(this)
        )
    }

    private fun refreshDriveState() {
        val script = Prefs.scriptUrl(this).isNotBlank()
        val folder = Prefs.folderId(this).isNotBlank()
        driveState.text = when {
            !Prefs.useDrive(this) -> getString(R.string.drive_off)
            script && folder -> getString(R.string.drive_ready)
            folder -> getString(R.string.drive_need_script)
            else -> getString(R.string.drive_need_all)
        }
    }

    private fun refreshPcState() {
        val addr = Prefs.pcAddr(this)
        pcState.text = when {
            !Prefs.usePc(this) -> getString(R.string.drive_off)
            addr.isBlank() -> ""
            else -> getString(R.string.pc_ok, Prefs.pcName(this).ifBlank { addr } + " · " + addr)
        }
    }

    private fun saveTextSettings() {
        val port = ftpPort.text.toString().toIntOrNull()?.takeIf { it in 1025..65535 } ?: 2121
        Prefs.setFtp(this, ftpUser.text.toString().trim().ifEmpty { "sony" }, ftpPass.text.toString().ifEmpty { "booth1234" }, port)
        Prefs.setWifi(this, wifiSsid.text.toString().trim(), wifiPass.text.toString())
        val pc = PcUpload.normalize(pcInput.text.toString())
        if (pc != Prefs.pcAddr(this)) { Prefs.setPcAddr(this, pc); Prefs.setPcName(this, "") }
    }

    // ---------- คอม Windows ----------

    private fun findPc() {
        pcState.text = getString(R.string.pc_searching)
        thread {
            val found = runCatching { PcUpload.scan() }.getOrNull()
            runOnUiThread {
                if (found == null) {
                    pcState.text = getString(R.string.pc_not_found)
                } else {
                    pcInput.setText(found.first)
                    Prefs.setPcAddr(this, found.first)
                    Prefs.setPcName(this, found.second)
                    Prefs.setUsePc(this, true)
                    findViewById<MaterialSwitch>(R.id.swPc).isChecked = true
                    pcState.text = getString(R.string.pc_found, found.second, found.first)
                    BoothLog.log(pcState.text.toString())
                }
            }
        }
    }

    private fun testPc(addr: String) {
        if (addr.isBlank()) { pcState.text = getString(R.string.pc_not_found); return }
        Prefs.setPcAddr(this, addr)
        pcState.text = getString(R.string.pc_searching)
        thread {
            val r = runCatching { PcUpload.ping(addr) }
            runOnUiThread {
                r.onSuccess { name ->
                    Prefs.setPcName(this, name)
                    pcState.text = getString(R.string.pc_ok, "$name · $addr")
                }.onFailure { pcState.text = getString(R.string.pc_fail, it.message ?: "") }
                BoothLog.log(pcState.text.toString())
            }
        }
    }

    // ---------- กรอบรูป ----------

    private fun saveFrame(uri: Uri, landscape: Boolean) {
        try {
            val dest = FrameProcessor.frameFile(this, landscape)
            contentResolver.openInputStream(uri)!!.use { input -> dest.outputStream().use { input.copyTo(it) } }
            BoothLog.log(getString(R.string.log_frame_saved, getString(if (landscape) R.string.side_land else R.string.side_port)))
            refreshFrames()
        } catch (e: Exception) {
            BoothLog.log(getString(R.string.log_frame_failed, e.message ?: ""))
        }
    }

    /** เลือกกรอบสำเร็จรูป (แนวตั้ง / แนวนอน) หรือไม่ใส่กรอบ */
    private fun showFramePresets() {
        val names = FrameProcessor.presets(this)
        val d = resources.displayMetrics.density
        val grid = android.widget.GridLayout(this).apply { columnCount = 2; setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), 0) }
        val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.frame_presets_title)
            .setView(android.widget.ScrollView(this).apply { addView(grid) })
            .setNegativeButton(R.string.btn_cancel, null)
            .create()
        fun cell(label: String, bmp: android.graphics.Bitmap?, onPick: () -> Unit) {
            val col = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
                layoutParams = android.widget.GridLayout.LayoutParams().apply {
                    width = 0; columnSpec = android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)
                }
                setOnClickListener { onPick(); dialog.dismiss() }
            }
            col.addView(ImageView(this).apply {
                setBackgroundColor(0xFF8FA8C8.toInt())
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(bmp)
                layoutParams = android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, (140 * d).toInt())
            })
            col.addView(TextView(this).apply { text = label; gravity = android.view.Gravity.CENTER; setPadding(0, (4 * d).toInt(), 0, 0) })
            grid.addView(col)
        }
        for (n in names) {
            val bmp = runCatching {
                assets.open("frames/$n").use { android.graphics.BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 8 }) }
            }.getOrNull()
            val side = getString(if (n.startsWith("l_")) R.string.side_land else R.string.side_port)
            cell(side, bmp) {
                runCatching { FrameProcessor.usePreset(this, n) }
                    .onSuccess { BoothLog.log(getString(R.string.log_frame_saved, side)); refreshFrames() }
                    .onFailure { BoothLog.log(getString(R.string.log_frame_failed, it.message ?: "")) }
            }
        }
        for (land in listOf(false, true)) {
            val side = getString(if (land) R.string.side_land else R.string.side_port)
            cell(getString(R.string.frame_none, side), null) {
                FrameProcessor.frameFile(this, land).delete()
                BoothLog.log(getString(R.string.frame_removed, side))
                refreshFrames()
            }
        }
        dialog.show()
    }

    private fun refreshFrames() {
        listOf(true to thumbLandscape, false to thumbPortrait).forEach { (land, view) ->
            val f = FrameProcessor.frameFile(this, land)
            if (f.exists()) {
                val o = BitmapFactory.Options().apply { inSampleSize = 8 }
                view.setImageBitmap(BitmapFactory.decodeFile(f.absolutePath, o))
            } else view.setImageDrawable(null)
        }
    }

    // ---------- Google Drive ----------

    private fun connectGoogle() {
        Identity.getAuthorizationClient(this).authorize(DriveApi.authRequest())
            .addOnSuccessListener { r ->
                val pi = r.pendingIntent
                if (r.hasResolution() && pi != null) {
                    googleConsent.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                } else {
                    BoothLog.log(getString(R.string.log_google_connected))
                }
            }
            .addOnFailureListener { BoothLog.log(getString(R.string.log_google_failed, DriveApi.explain(it))) }
    }

    private fun saveAndTestFolder() {
        val script = scriptInput.text.toString().trim()
        if (script.isNotEmpty() && !ScriptUpload.isScriptUrl(script)) {
            BoothLog.log(getString(R.string.log_script_bad_url))
            return
        }
        Prefs.setScriptUrl(this, script)
        NetMonitor.recheckGallery()
        val id = Prefs.parseFolderId(folderInput.text.toString())
        if (id.isBlank()) { BoothLog.log(getString(R.string.log_folder_missing)); return }
        Prefs.setFolderId(this, id)
        folderInput.setText(id)
        refreshDriveState()
        BoothLog.log(getString(R.string.log_testing))
        val via = if (script.isNotEmpty()) getString(R.string.via_script) else ""
        thread {
            try {
                val name = if (script.isNotEmpty()) ScriptUpload.ping(script, id)
                else DriveApi.folderName(DriveApi.token(this), id)
                Prefs.setFolderName(this, name)
                BoothLog.log(App.s(R.string.log_folder_ok, name, via))
            } catch (e: DriveApi.NeedsUserConsent) {
                BoothLog.log(App.s(R.string.log_not_connected))
            } catch (e: Exception) {
                BoothLog.log(App.s(R.string.log_folder_fail, DriveApi.explain(e)))
            }
        }
    }
}
