package com.boss.photobooth

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.IOException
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
            BoothLog.log("เปิดเซิร์ฟเวอร์แล้ว พอร์ต ${Prefs.ftpPort(this)} รอรูปจากกล้อง…")
        } catch (e: IOException) {
            BoothLog.log("เปิดเซิร์ฟเวอร์ไม่ได้: ${e.message}")
            stopSelf()
        }
        return START_STICKY
    }

    private fun onReceived(file: File) {
        val ext = file.extension.lowercase()
        if (ext != "jpg" && ext != "jpeg") {
            BoothLog.log("ข้าม ${file.name} (ไม่ใช่ JPEG)")
            return
        }
        BoothLog.log("📷 ได้รับรูป ${file.name}")
        worker.execute {
            try {
                val outDir = File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "framed")
                val r = FrameProcessor.process(this, file, outDir, Prefs.filter(this), Prefs.maxEdge(this))
                val side = if (r.landscape) "แนวนอน" else "แนวตั้ง"
                BoothLog.log(if (r.framed) "ใส่กรอบ$side แล้ว" else "รูป$side (ยังไม่ได้เลือกกรอบ$side)")
                PhotoStore.add(this, r.file)
                BoothLog.photo(r.file)
                val folder = Prefs.folderId(this)
                if (folder.isBlank()) BoothLog.log("ยังไม่ได้ใส่ลิงก์โฟลเดอร์ Drive จึงยังไม่อัปโหลด")
                else UploadWorker.enqueue(this, r.file, folder)
            } catch (t: Throwable) {
                BoothLog.log("ใส่กรอบไม่สำเร็จ: ${t.message}")
            }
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
            .setContentTitle("Photo Booth ทำงานอยู่")
            .setContentText("รอรูปจากกล้อง แล้วใส่กรอบและอัปขึ้น Google Drive")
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
        BoothLog.log("ปิดเซิร์ฟเวอร์แล้ว")
        super.onDestroy()
    }
}
