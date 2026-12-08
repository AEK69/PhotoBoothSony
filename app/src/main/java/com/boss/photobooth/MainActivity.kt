package com.boss.photobooth

import android.Manifest
import android.app.Dialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** หน้าบูธ: แสดงรูปล่าสุดเต็มจอ พร้อม QR ให้แขกสแกนรับรูป */
class MainActivity : AppCompatActivity(), BoothLog.Listener {

    private lateinit var statusChip: TextView
    private lateinit var connInfo: TextView
    private lateinit var folderInfo: TextView
    private lateinit var photoView: ImageView
    private lateinit var emptyState: View
    private lateinit var photoTime: TextView
    private lateinit var qrBadge: View
    private lateinit var qrSmall: ImageView
    private lateinit var uploadBadge: TextView
    private lateinit var recentScroll: View
    private lateinit var recentStrip: LinearLayout
    private lateinit var btnServer: MaterialButton
    private lateinit var btnQr: MaterialButton
    private lateinit var lastLog: TextView

    /** รูปที่กำลังแสดงอยู่ (null = แสดงรูปล่าสุด) */
    private var currentPath: String? = null
    private val thumbs = HashMap<String, Bitmap>()
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.US)

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        startServer()
    }
    private val updateTicker = object : Runnable {
        override fun run() {
            AppUpdater.check(this@MainActivity)
            statusChip.postDelayed(this, 60_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        statusChip = findViewById(R.id.statusChip)
        connInfo = findViewById(R.id.connInfo)
        folderInfo = findViewById(R.id.folderInfo)
        folderInfo.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        photoView = findViewById(R.id.photo)
        emptyState = findViewById(R.id.emptyState)
        photoTime = findViewById(R.id.photoTime)
        qrBadge = findViewById(R.id.qrBadge)
        qrSmall = findViewById(R.id.qrSmall)
        uploadBadge = findViewById(R.id.uploadBadge)
        recentScroll = findViewById(R.id.recentScroll)
        recentStrip = findViewById(R.id.recentStrip)
        btnServer = findViewById(R.id.btnServer)
        btnQr = findViewById(R.id.btnQr)
        lastLog = findViewById(R.id.lastLog)

        setupFilters()
        findViewById<View>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        btnQr.setOnClickListener { showQrDialog() }
        qrBadge.setOnClickListener { showQrDialog() }
        btnServer.setOnClickListener { toggleServer() }
    }

    override fun onResume() {
        super.onResume()
        BoothLog.addListener(this)
        lastLog.text = BoothLog.history().firstOrNull() ?: ""
        refreshStatus()
        showCurrent()
        renderRecent()
        statusChip.removeCallbacks(updateTicker)
        statusChip.post(updateTicker)
    }

    override fun onPause() {
        statusChip.removeCallbacks(updateTicker)
        BoothLog.removeListener(this)
        super.onPause()
    }

    // ---------- เหตุการณ์จากเบื้องหลัง ----------

    override fun onLog(line: String) {
        lastLog.text = line
        refreshStatus()
    }

    override fun onPhoto(file: File) {
        currentPath = null // รูปใหม่เข้ามา แสดงรูปล่าสุดทันที
        showCurrent()
        renderRecent()
    }

    override fun onUploaded(file: File, url: String) {
        if (currentEntry()?.path == file.absolutePath) showCurrent()
    }

    // ---------- แสดงรูป ----------

    private fun currentEntry(): PhotoStore.Entry? {
        val all = PhotoStore.all(this)
        return currentPath?.let { p -> all.firstOrNull { it.path == p } } ?: all.firstOrNull()
    }

    private fun showCurrent() {
        val e = currentEntry()
        if (e == null) {
            photoView.setImageDrawable(null)
            emptyState.visibility = View.VISIBLE
            photoTime.visibility = View.GONE
            qrBadge.visibility = View.GONE
            uploadBadge.visibility = View.GONE
            return
        }
        emptyState.visibility = View.GONE
        val latest = PhotoStore.all(this).firstOrNull()?.path == e.path
        photoTime.text = (if (latest) "รูปล่าสุด · " else "รูปเมื่อ ") + timeFmt.format(Date(e.time))
        photoTime.visibility = View.VISIBLE

        val path = e.path
        thread {
            val bmp = Images.decode(path, 1600)
            runOnUiThread { if (currentEntry()?.path == path) photoView.setImageBitmap(bmp) }
        }

        val url = e.url
        if (url != null) {
            qrSmall.setImageBitmap(Qr.make(url, 360))
            qrBadge.visibility = View.VISIBLE
            uploadBadge.visibility = View.GONE
        } else {
            qrBadge.visibility = View.GONE
            uploadBadge.text = when {
                Prefs.folderId(this).isBlank() -> "ยังไม่ได้เลือกโฟลเดอร์ · ไปที่ ⚙ ตั้งค่า"
                Prefs.scriptUrl(this).isBlank() -> "รอใส่ลิงก์ Apps Script · ไปที่ ⚙ ตั้งค่า"
                else -> "⏳ กำลังอัปโหลด…"
            }
            uploadBadge.visibility = View.VISIBLE
        }
    }

    private fun renderRecent() {
        val all = PhotoStore.all(this).take(30)
        recentScroll.visibility = if (all.size > 1) View.VISIBLE else View.GONE
        recentStrip.removeAllViews()
        val size = (64 * resources.displayMetrics.density).toInt()
        val gap = (8 * resources.displayMetrics.density).toInt()
        val selected = currentEntry()?.path
        for (e in all) {
            val iv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = gap }
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_card)
                if (e.path == selected) foreground = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_thumb_selected)
                contentDescription = "รูปเมื่อ " + timeFmt.format(Date(e.time))
                setOnClickListener {
                    currentPath = e.path
                    showCurrent()
                    renderRecent()
                }
            }
            val cached = thumbs[e.path]
            if (cached != null) iv.setImageBitmap(cached)
            else thread {
                val b = Images.decode(e.path, 200) ?: return@thread
                runOnUiThread {
                    if (thumbs.size > 60) thumbs.clear()
                    thumbs[e.path] = b
                    iv.setImageBitmap(b)
                }
            }
            recentStrip.addView(iv)
        }
    }

    private fun showQrDialog() {
        val e = currentEntry()
        val url = e?.url
        when {
            e == null -> { toast("ยังไม่มีรูป"); return }
            url == null -> {
                toast(if (Prefs.scriptUrl(this).isBlank() || Prefs.folderId(this).isBlank())
                    "ตั้งค่า Google Drive ก่อน (ปุ่ม ⚙ ตั้งค่า)" else "กำลังอัปโหลดรูปนี้ รอสักครู่ QR จะขึ้นเอง")
                return
            }
        }
        val d = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val v = layoutInflater.inflate(R.layout.dialog_qr, null)
        v.findViewById<ImageView>(R.id.qrBig).setImageBitmap(Qr.make(url!!, 900))
        val photo = v.findViewById<ImageView>(R.id.qrPhoto)
        val path = e!!.path
        thread {
            val b = Images.decode(path, 600)
            runOnUiThread { photo.setImageBitmap(b) }
        }
        v.findViewById<View>(R.id.btnClose).setOnClickListener { d.dismiss() }
        v.setOnClickListener { d.dismiss() }
        d.setContentView(v)
        d.show()
    }

    // ---------- เซิร์ฟเวอร์ / สถานะ ----------

    private fun toggleServer() {
        if (FtpService.running) {
            stopService(Intent(this, FtpService::class.java))
            btnServer.postDelayed({ refreshStatus(); AppUpdater.check(this) }, 800)
        } else if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startServer()
        }
    }

    private fun startServer() {
        ContextCompat.startForegroundService(this, Intent(this, FtpService::class.java))
        btnServer.postDelayed({ refreshStatus() }, 600)
    }

    private fun refreshStatus() {
        val on = FtpService.running
        statusChip.text = if (on) "●  กำลังรับรูปจากกล้อง" else "●  หยุดรับรูป"
        statusChip.setTextColor(ContextCompat.getColor(this, if (on) R.color.booth_green else R.color.booth_muted))
        btnServer.text = if (on) "■  หยุดรับรูป" else "▶  เริ่มรับรูป"
        btnServer.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (on) R.color.booth_red else R.color.booth_green)
        )
        btnServer.setTextColor(ContextCompat.getColor(this, R.color.booth_on_accent))

        val ip = Net.localIpv4().firstOrNull()?.second
        connInfo.text = if (ip == null) "ยังไม่มีเครือข่าย · เปิดฮอตสปอตหรือ USB tethering"
        else "กล้องต่อที่ $ip  พอร์ต ${Prefs.ftpPort(this)}"

        val folderId = Prefs.folderId(this)
        val folderName = Prefs.folderName(this)
        folderInfo.text = when {
            folderId.isBlank() -> "📁 ยังไม่ได้เลือกโฟลเดอร์ Drive · แตะเพื่อตั้งค่า"
            Prefs.scriptUrl(this).isBlank() -> "📁 ${folderName.ifBlank { "โฟลเดอร์ Drive" }} · ยังไม่ได้ใส่ลิงก์ Apps Script · แตะเพื่อตั้งค่า"
            else -> "📁 อัปเข้า: ${folderName.ifBlank { "โฟลเดอร์ Drive" }} · แตะเพื่อเปลี่ยน"
        }

        // ระหว่างรับรูป ไม่ให้จอดับ แขกจะได้เห็นรูปและ QR ตลอด
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun setupFilters() {
        val group = findViewById<ChipGroup>(R.id.filterGroup)
        val current = Prefs.filter(this)
        PhotoFilter.values().forEach { f ->
            val chip = layoutInflater.inflate(R.layout.chip_filter, group, false) as Chip
            chip.id = View.generateViewId()
            chip.text = f.label
            group.addView(chip)
            chip.isChecked = f == current
            chip.setOnCheckedChangeListener { _, checked ->
                if (checked) {
                    Prefs.setFilter(this, f)
                    BoothLog.log("เปลี่ยนฟิลเตอร์เป็น ${f.label} (มีผลกับรูปถัดไป)")
                }
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
