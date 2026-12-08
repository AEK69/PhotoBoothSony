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

/** หน้าบูธ: แสดงรูปล่าสุดเต็มจอ พร้อม QR ให้แขกสแกนรับรูป (รองรับแนวตั้ง/แนวนอน มือถือ/แท็บเล็ต) */
class MainActivity : AppCompatActivity(), BoothLog.Listener {

    private lateinit var statusChip: TextView
    private lateinit var connInfo: TextView
    private lateinit var folderInfo: TextView
    private lateinit var netChip: TextView
    private lateinit var queueChip: TextView
    private lateinit var banner: TextView
    private lateinit var photoView: ImageView
    private lateinit var emptyState: View
    private lateinit var photoTime: TextView
    private lateinit var qrBadge: View
    private lateinit var qrSmall: ImageView
    private lateinit var qrKind: TextView
    private lateinit var uploadBadge: TextView
    private lateinit var recentScroll: View
    private lateinit var recentStrip: LinearLayout
    private lateinit var btnServer: MaterialButton
    private lateinit var btnQr: MaterialButton
    private lateinit var lastLog: TextView

    /** ลิงก์สำหรับ QR · local = ต้องต่อ Wi‑Fi วงเดียวกับบูธ */
    private data class Link(val url: String, val local: Boolean)

    /** รูปที่กำลังแสดงอยู่ (null = แสดงรูปล่าสุด) */
    private var currentPath: String? = null
    private var shownQr: String? = null
    private val thumbs = HashMap<String, Bitmap>()
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.US)
    private val hideBanner = Runnable { banner.visibility = View.GONE }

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
        currentPath = savedInstanceState?.getString("current")
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        statusChip = findViewById(R.id.statusChip)
        connInfo = findViewById(R.id.connInfo)
        folderInfo = findViewById(R.id.folderInfo)
        netChip = findViewById(R.id.netChip)
        queueChip = findViewById(R.id.queueChip)
        banner = findViewById(R.id.banner)
        photoView = findViewById(R.id.photo)
        emptyState = findViewById(R.id.emptyState)
        photoTime = findViewById(R.id.photoTime)
        qrBadge = findViewById(R.id.qrBadge)
        qrSmall = findViewById(R.id.qrSmall)
        qrKind = findViewById(R.id.qrKind)
        uploadBadge = findViewById(R.id.uploadBadge)
        recentScroll = findViewById(R.id.recentScroll)
        recentStrip = findViewById(R.id.recentStrip)
        btnServer = findViewById(R.id.btnServer)
        btnQr = findViewById(R.id.btnQr)
        lastLog = findViewById(R.id.lastLog)

        setupFilters()
        val openSettings = View.OnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        findViewById<View>(R.id.btnSettings).setOnClickListener(openSettings)
        folderInfo.setOnClickListener(openSettings)
        btnQr.setOnClickListener { showQrDialog() }
        qrBadge.setOnClickListener { showQrDialog() }
        btnServer.setOnClickListener { toggleServer() }
        banner.setOnClickListener { banner.visibility = View.GONE }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("current", currentPath)
    }

    override fun onResume() {
        super.onResume()
        BoothLog.addListener(this)
        LocalServer.ensure(this)
        lastLog.text = BoothLog.history().firstOrNull() ?: ""
        refreshStatus()
        refreshNet()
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
        if (currentEntry()?.path == file.absolutePath) showQrOnly()
    }

    override fun onNet() {
        refreshNet()
        // เน็ตเปลี่ยน → QR แบบอัตโนมัติอาจต้องสลับระหว่าง Drive กับ Wi‑Fi
        showQrOnly()
    }

    override fun onAlert(msg: String) {
        banner.text = msg
        val good = NetMonitor.state == NetMonitor.State.GOOD
        banner.setBackgroundResource(if (good) R.drawable.bg_chip else R.drawable.bg_banner)
        banner.visibility = View.VISIBLE
        banner.removeCallbacks(hideBanner)
        banner.postDelayed(hideBanner, if (good) 4000L else 12000L)
    }

    // ---------- สัญญาณเน็ต ----------

    private fun refreshNet() {
        val st = NetMonitor.state
        val (text, color) = when (st) {
            NetMonitor.State.GOOD -> getString(R.string.net_good) to R.color.booth_green
            NetMonitor.State.WEAK -> getString(R.string.net_weak) to R.color.booth_amber
            NetMonitor.State.NONE -> getString(R.string.net_none) to R.color.booth_red
            NetMonitor.State.CHECKING -> getString(R.string.net_checking) to R.color.booth_muted
        }
        val bps = NetMonitor.uploadBps
        val speed = when {
            bps <= 0 || st == NetMonitor.State.NONE -> ""
            bps >= 1_000_000 -> "  " + getString(R.string.net_speed, String.format(Locale.US, "%.1f MB/s", bps / 1_000_000.0))
            else -> "  " + getString(R.string.net_speed, "${bps / 1000} KB/s")
        }
        netChip.text = text + speed
        netChip.setTextColor(ContextCompat.getColor(this, color))
        val n = NetMonitor.pending
        queueChip.visibility = if (n > 0) View.VISIBLE else View.GONE
        queueChip.text = getString(R.string.queue_pending, n)
    }

    // ---------- แสดงรูป ----------

    private fun currentEntry(): PhotoStore.Entry? {
        val all = PhotoStore.all(this)
        return currentPath?.let { p -> all.firstOrNull { it.path == p } } ?: all.firstOrNull()
    }

    /** Drive ใช้งานได้จริง (เปิดใช้ + โฟลเดอร์ + ลิงก์ Apps Script) */
    private fun driveWorks() = Prefs.driveReady(this) && Prefs.scriptUrl(this).isNotBlank()

    private fun linkFor(e: PhotoStore.Entry): Link? {
        val local = (e.pcUrl ?: LocalServer.photoUrl(e))?.let { Link(it, true) }
        val drive = e.url?.let { Link(it, false) }
        val online = NetMonitor.state != NetMonitor.State.NONE
        return when (Prefs.qrMode(this)) {
            "drive" -> drive
            "local" -> local
            else -> when {
                drive != null && online -> drive
                driveWorks() && online -> null // รออัปขึ้น Drive สักครู่
                else -> local
            }
        }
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
        val time = timeFmt.format(Date(e.time))
        photoTime.text = getString(if (latest) R.string.photo_latest else R.string.photo_at, time)
        photoTime.visibility = View.VISIBLE

        val path = e.path
        thread {
            val bmp = Images.decode(path, 1600)
            runOnUiThread { if (currentEntry()?.path == path) photoView.setImageBitmap(bmp) }
        }
        showQrOnly()
    }

    /** อัปเดตเฉพาะ QR / ป้ายสถานะ (ไม่โหลดรูปใหม่) */
    private fun showQrOnly() {
        val e = currentEntry() ?: return
        val link = linkFor(e)
        if (link != null) {
            if (shownQr != link.url) {
                qrSmall.setImageBitmap(Qr.make(link.url, 360))
                shownQr = link.url
            }
            qrKind.text = if (link.local) "📶 Wi‑Fi · " + getString(R.string.qr_badge_hint) else getString(R.string.qr_badge_hint)
            qrBadge.visibility = View.VISIBLE
            uploadBadge.visibility = View.GONE
        } else {
            shownQr = null
            qrBadge.visibility = View.GONE
            uploadBadge.text = when {
                Prefs.driveReady(this) && Prefs.scriptUrl(this).isBlank() -> getString(R.string.badge_need_script)
                driveWorks() || Prefs.pcReady(this) -> getString(R.string.badge_uploading)
                LocalServer.ip() == null -> getString(R.string.conn_none)
                else -> getString(R.string.badge_no_dest)
            }
            uploadBadge.visibility = View.VISIBLE
        }
    }

    private fun renderRecent() {
        val all = PhotoStore.all(this).take(40)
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
                contentDescription = getString(R.string.photo_at, timeFmt.format(Date(e.time)))
                setOnClickListener {
                    currentPath = e.path
                    showCurrent()
                    renderRecent()
                }
            }
            val cached = thumbs[e.path]
            if (cached != null) iv.setImageBitmap(cached)
            else thread {
                val src = if (e.thumb.exists()) e.thumb.path else e.path
                val b = Images.decode(src, 200) ?: return@thread
                runOnUiThread {
                    if (thumbs.size > 80) thumbs.clear()
                    thumbs[e.path] = b
                    iv.setImageBitmap(b)
                }
            }
            recentStrip.addView(iv)
        }
    }

    private fun showQrDialog() {
        val e = currentEntry()
        if (e == null) { toast(getString(R.string.toast_no_photo)); return }
        val link = linkFor(e)
        if (link == null) {
            toast(getString(if (driveWorks() || Prefs.pcReady(this)) R.string.toast_wait_upload else R.string.toast_setup_dest))
            return
        }
        val d = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val v = layoutInflater.inflate(R.layout.dialog_qr, null)
        v.findViewById<ImageView>(R.id.qrBig).setImageBitmap(Qr.make(link.url, 900))
        if (link.local) {
            v.findViewById<View>(R.id.qrLocalHint).visibility = View.VISIBLE
            val ssid = Prefs.wifiSsid(this)
            if (ssid.isNotBlank()) {
                val pass = Prefs.wifiPass(this)
                v.findViewById<View>(R.id.wifiBox).visibility = View.VISIBLE
                v.findViewById<ImageView>(R.id.qrWifi).setImageBitmap(Qr.make(wifiQr(ssid, pass), 400))
                v.findViewById<TextView>(R.id.wifiInfo).text = getString(R.string.qr_wifi_info, ssid, pass.ifBlank { "-" })
            }
        }
        val photo = v.findViewById<ImageView>(R.id.qrPhoto)
        val path = e.path
        thread {
            val b = Images.decode(path, 600)
            runOnUiThread { photo.setImageBitmap(b) }
        }
        v.findViewById<View>(R.id.btnClose).setOnClickListener { d.dismiss() }
        v.setOnClickListener { d.dismiss() }
        d.setContentView(v)
        d.show()
    }

    /** QR สำหรับต่อ Wi‑Fi อัตโนมัติ (กล้องมือถือ iPhone/Android สแกนแล้วต่อได้เลย) */
    private fun wifiQr(ssid: String, pass: String): String {
        fun esc(s: String) = buildString { s.forEach { ch -> if (ch in "\\;,:\"") append('\\'); append(ch) } }
        return if (pass.isBlank()) "WIFI:T:nopass;S:${esc(ssid)};;" else "WIFI:T:WPA;S:${esc(ssid)};P:${esc(pass)};;"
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
        statusChip.text = getString(if (on) R.string.status_receiving else R.string.status_stopped)
        statusChip.setTextColor(ContextCompat.getColor(this, if (on) R.color.booth_green else R.color.booth_muted))
        btnServer.text = getString(if (on) R.string.btn_stop else R.string.btn_start)
        btnServer.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (on) R.color.booth_red else R.color.booth_green)
        )
        btnServer.setTextColor(ContextCompat.getColor(this, R.color.booth_on_accent))

        val ip = LocalServer.ip()
        connInfo.text = if (ip == null) getString(R.string.conn_none)
        else getString(R.string.conn_info, ip, Prefs.ftpPort(this))

        // ที่เก็บรูปที่เปิดใช้อยู่
        val parts = ArrayList<String>()
        if (Prefs.saveGallery(this)) parts.add(getString(R.string.dest_phone))
        if (Prefs.driveReady(this)) parts.add(
            if (Prefs.scriptUrl(this).isBlank()) getString(R.string.dest_drive_noscript)
            else getString(R.string.dest_drive, Prefs.folderName(this).ifBlank { getString(R.string.drive_default_name) })
        )
        if (Prefs.pcReady(this)) parts.add(getString(R.string.dest_pc) + Prefs.pcName(this).let { if (it.isBlank()) "" else " $it" })
        folderInfo.text = (if (parts.isEmpty()) getString(R.string.badge_no_dest) else parts.joinToString("   ")) +
                "  · " + getString(R.string.dest_tap)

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
            chip.text = getString(f.labelRes)
            group.addView(chip)
            chip.isChecked = f == current
            chip.setOnCheckedChangeListener { _, checked ->
                if (checked) {
                    Prefs.setFilter(this, f)
                    BoothLog.log(getString(R.string.filter_changed, getString(f.labelRes)))
                }
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
