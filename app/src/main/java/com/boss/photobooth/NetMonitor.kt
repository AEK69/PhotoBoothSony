package com.boss.photobooth

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * ตรวจสัญญาณอินเทอร์เน็ตทุก ~10 วินาที: ไม่มีเน็ต / อ่อน / แรง
 * ใช้เวลาตอบสนองของ Google, ความแรง Wi‑Fi และความเร็วอัปโหลดล่าสุด
 * เปลี่ยนสถานะเมื่อไหร่ จะแจ้งเตือนบนหน้าจอและในแถบแจ้งเตือน
 */
object NetMonitor {
    enum class State { CHECKING, GOOD, WEAK, NONE }

    @Volatile var state = State.CHECKING
        private set
    @Volatile var latencyMs = 0L
        private set
    /** ความเร็วอัปโหลดล่าสุด (ไบต์/วินาที) 0 = ยังไม่รู้ */
    @Volatile var uploadBps = 0L
        private set
    @Volatile private var uploadAt = 0L
    @Volatile var pending = 0
        private set

    private const val CHANNEL = "net"
    @Volatile private var galleryCheckedAt = 0L

    /** ให้เช็กหน้าแกลเลอรีใหม่ในรอบถัดไป (เช่น หลังเปลี่ยนลิงก์สคริปต์) */
    fun recheckGallery() { galleryCheckedAt = 0L }
    private var started = false

    fun start(c: Context) {
        if (started) return
        started = true
        val app = c.applicationContext
        thread(name = "net-monitor", isDaemon = true) {
            while (true) {
                runCatching { tick(app) }
                Thread.sleep(if (state == State.GOOD) 10_000L else 5_000L)
            }
        }
    }

    fun reportUpload(bytes: Long, ms: Long) {
        if (ms <= 0) return
        uploadBps = bytes * 1000 / ms
        uploadAt = System.currentTimeMillis()
    }

    private fun tick(c: Context) {
        pending = runCatching {
            WorkManager.getInstance(c).getWorkInfosByTag(UploadWorker.TAG).get()
                .count { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
        }.getOrDefault(0)

        val cm = c.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        var next: State
        if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            next = State.NONE
        } else {
            val ms = probe()
            latencyMs = ms
            next = when {
                ms < 0 -> State.NONE
                ms > 1500 -> State.WEAK
                else -> State.GOOD
            }
            if (next == State.GOOD) {
                // Wi‑Fi สัญญาณต่ำ หรืออัปโหลดล่าสุดช้ากว่า ~150 KB/s ถือว่าอ่อน
                val rssi = if (Build.VERSION.SDK_INT >= 29) caps.signalStrength else Int.MIN_VALUE
                val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                val recentSlow = uploadBps in 1 until 150_000 && System.currentTimeMillis() - uploadAt < 120_000
                if ((wifi && rssi != Int.MIN_VALUE && rssi < -78) || recentSlow) next = State.WEAK
            }
        }
        // ทุก ~5 นาที: เช็กว่าสคริปต์ Google มีหน้าแกลเลอรีสำหรับแขกหรือยัง
        val script = Prefs.scriptUrl(c)
        if (next != State.NONE && script.isNotBlank() && System.currentTimeMillis() - galleryCheckedAt > 5 * 60_000) {
            galleryCheckedAt = System.currentTimeMillis()
            runCatching { Prefs.setScriptGallery(c, ScriptUpload.supportsGallery(script)) }
        }
        // ทุก ~1 นาที: ตัดรูปที่ถูกลบออกจากโฟลเดอร์ Drive แล้ว
        if (next != State.NONE) runCatching { if (DriveSync.run(c, 60_000) > 0) BoothLog.net() }
        val prev = state
        state = next
        BoothLog.net()
        if (prev != next && prev != State.CHECKING) alert(c, prev, next)
    }

    /** เวลาที่ใช้ขอหน้า generate_204 ของ Google (ms) หรือ -1 ถ้าไม่ได้ */
    private fun probe(): Long {
        val t0 = System.currentTimeMillis()
        return try {
            val conn = URL("https://www.gstatic.com/generate_204").openConnection() as HttpURLConnection
            conn.connectTimeout = 5000; conn.readTimeout = 5000
            conn.useCaches = false
            val code = conn.responseCode
            conn.disconnect()
            if (code == 204) System.currentTimeMillis() - t0 else -1
        } catch (e: Exception) { -1 }
    }

    private fun alert(c: Context, prev: State, next: State) {
        val msg = when (next) {
            State.NONE -> App.s(R.string.alert_none)
            State.WEAK -> App.s(R.string.alert_weak)
            State.GOOD -> if (prev == State.NONE || prev == State.WEAK) App.s(R.string.alert_back) else return
            State.CHECKING -> return
        }
        BoothLog.alert(msg)
        BoothLog.log(msg)
        // แจ้งเตือนในแถบด้านบนด้วย (เฉพาะตอนเปิดใช้ Google Drive เพราะต้องใช้เน็ต)
        if (!Prefs.driveReady(c)) return
        runCatching {
            val nm = c.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, App.s(R.string.notif_net_channel), NotificationManager.IMPORTANCE_DEFAULT))
            }
            val n = NotificationCompat.Builder(c, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle(msg)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build()
            nm.notify(2, n)
        }
    }
}
