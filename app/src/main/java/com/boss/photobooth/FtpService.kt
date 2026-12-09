package com.boss.photobooth

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors

/** บริการเบื้องหลัง: เปิดเซิร์ฟเวอร์ FTP รอรูปจากกล้อง แล้วใส่กรอบ + อัปโหลด */
class FtpService : Service() {

    companion object {
        @Volatile var running = false
            private set
        private const val CHANNEL = "booth"
    }

    private var server: MiniFtpServer? = null
    private val worker = Executors.newSingleThreadExecutor()
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (server != null) return START_STICKY
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(1, notif)
        }
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "photobooth:ftp").apply { acquire() }

        val root = File(getExternalFilesDir(null), "incoming")
        val s = MiniFtpServer(Prefs.ftpPort(this), Prefs.ftpUser(this), Prefs.ftpPass(this), root, ::onReceived)
        try {
            s.start()
            server = s
            running = true
            BoothLog.log(App.s(R.string.log_server_started, Prefs.ftpPort(this)))
            LocalServer.ensure(this)
            // เตือนถ้า IP มือถือเปลี่ยนไปจากที่กล้องเคยตั้งไว้ (เช่น เปลี่ยน Wi‑Fi)
            val now = LocalServer.ip()
            val last = Prefs.camIp(this)
            if (now != null && last.isNotEmpty() && now != last) {
                val msg = App.s(R.string.alert_ip_changed, last, now, Prefs.ftpPort(this))
                BoothLog.log(msg); BoothLog.alert(msg)
            }
        } catch (e: IOException) {
            BoothLog.log(App.s(R.string.log_server_failed, e.message ?: ""))
            stopSelf()
        }
        return START_STICKY
    }

    /** ชื่อรูปที่รับแล้วในรอบนี้ (กันรูปซ้ำเมื่อกล้องส่งทั้ง RAW และ JPEG) */
    private val done = java.util.Collections.synchronizedSet(HashSet<String>())

    private fun onReceived(received: File, ms: Long) {
        var file = received
        val base = file.nameWithoutExtension.uppercase(Locale.US)
        if (RawJpeg.isRaw(file)) {
            // กล้องถ่าย RAW: ดึง JPEG ขนาดเต็มที่ฝังในไฟล์ออกมาใช้ แล้วลบ RAW ทิ้ง (ต้นฉบับยังอยู่ในการ์ดกล้อง)
            if (base in done) { file.delete(); return }
            val jpg = try { RawJpeg.extract(file, File(file.parentFile, file.nameWithoutExtension + ".JPG")) } catch (e: Exception) { null }
            file.delete()
            if (jpg == null) {
                BoothLog.log(App.s(R.string.log_skip_nonjpeg, received.name))
                return
            }
            BoothLog.log(App.s(R.string.log_raw_extracted, received.name))
            file = jpg
        } else {
            val ext = file.extension.lowercase()
            if (ext != "jpg" && ext != "jpeg") {
                BoothLog.log(App.s(R.string.log_skip_nonjpeg, file.name))
                return
            }
            if (base in done) return
        }
        done.add(base)
        val mb = String.format(Locale.US, "%.1f MB", file.length() / 1_000_000.0)
        BoothLog.log(App.s(R.string.log_received, file.name, mb, String.format(Locale.US, "%.1f", ms / 1000.0)))
        worker.execute {
            try {
                val outDir = File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "framed")
                val r = FrameProcessor.process(this, file, outDir, Prefs.filter(this), Prefs.maxEdge(this), Prefs.defaultAdjust(this))
                val side = App.s(if (r.landscape) R.string.side_land else R.string.side_port)
                BoothLog.log(if (r.framed) App.s(R.string.log_framed, side) else App.s(R.string.log_no_frame, side))
                PhotoStore.add(this, r.file)
                BoothLog.photo(r.file)
                FaceIndex.add(r.file)
                dispatch(r.file)
            } catch (t: Throwable) {
                BoothLog.log(App.s(R.string.log_process_failed, t.message ?: ""))
            }
        }
    }

    /** ส่งรูปไปยังที่เก็บที่เลือกไว้ */
    private fun dispatch(f: File) {
        var any = false
        if (Prefs.saveGallery(this)) { any = true; saveToGallery(f) }
        if (Prefs.driveReady(this) && Prefs.driveAuto(this)) { any = true; UploadWorker.enqueueDrive(this, f, Prefs.folderId(this)) }
        if (Prefs.driveReady(this) && !Prefs.driveAuto(this)) any = true // ช่างภาพเลือกอัปเองในหน้าคลังรูป
        if (Prefs.pcReady(this)) { any = true; UploadWorker.enqueuePc(this, f) }
        if (!any) BoothLog.log(App.s(R.string.log_no_dest))
    }

    /** บันทึกลงคลังรูปของมือถือ (แอป Gallery / Photos → อัลบั้ม PhotoBooth) */
    private fun saveToGallery(f: File) {
        if (Build.VERSION.SDK_INT < 29) return
        try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, f.name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/PhotoBooth")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw java.io.IOException("insert failed")
            contentResolver.openOutputStream(uri)!!.use { os -> f.inputStream().use { it.copyTo(os, 256 * 1024) } }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
        } catch (e: Exception) {
            BoothLog.log(App.s(R.string.log_gallery_failed, e.message ?: ""))
        }
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Photo Booth", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(App.s(R.string.notif_title))
            .setContentText(App.s(R.string.notif_text))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        server?.stop()
        server = null
        running = false
        worker.shutdown()
        wakeLock?.let { if (it.isHeld) it.release() }
        BoothLog.log(App.s(R.string.log_server_stopped))
        super.onDestroy()
    }
}
