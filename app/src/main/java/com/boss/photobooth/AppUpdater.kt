package com.boss.photobooth

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * อัปเดตแอปเองจาก GitHub Releases (แท็ก latest ที่ GitHub Actions สร้างทุกครั้งที่ push)
 * - เช็กเลขเวอร์ชันจาก version.txt ทุกนาทีที่เปิดแอปอยู่
 * - ถ้ามีเวอร์ชันใหม่ จะดาวน์โหลดแล้วติดตั้งเอง
 * - ถ้ากำลังรับรูปจากกล้องอยู่ จะรอจนกดหยุดรับรูปก่อน เพื่อไม่ให้งานสะดุด
 */
object AppUpdater {
    private const val BASE = "https://github.com/AEK69/PhotoBoothSony/releases/download/latest/"
    const val ACTION_STATUS = "com.boss.photobooth.UPDATE_STATUS"

    @Volatile private var busy = false
    @Volatile private var lastInstallAt = 0L
    @Volatile private var waitingLogged = 0

    fun check(ctx: Context) {
        if (busy) return
        if (System.currentTimeMillis() - lastInstallAt < 3 * 60_000) return
        busy = true
        val app = ctx.applicationContext
        thread {
            try {
                val latest = fetchText(BASE + "version.txt").trim().toIntOrNull() ?: return@thread
                if (latest <= BuildConfig.VERSION_CODE) return@thread
                if (FtpService.running) {
                    if (waitingLogged != latest) {
                        waitingLogged = latest
                        BoothLog.log(App.s(R.string.log_update_waiting, latest))
                    }
                    return@thread
                }
                val apk = download(app, latest)
                BoothLog.log(App.s(R.string.log_update_installing, latest))
                lastInstallAt = System.currentTimeMillis()
                install(app, apk)
            } catch (e: Exception) {
                android.util.Log.w("PhotoBooth", "update check failed", e)
            } finally {
                busy = false
            }
        }
    }

    private fun fetchText(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 15000
        c.setRequestProperty("Cache-Control", "no-cache")
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().readText()
        } finally { c.disconnect() }
    }

    private fun download(ctx: Context, version: Int): File {
        val dir = File(ctx.cacheDir, "update").apply { mkdirs() }
        val dest = File(dir, "app-$version.apk")
        if (dest.exists() && dest.length() > 0) return dest
        dir.listFiles()?.forEach { it.delete() }
        BoothLog.log(App.s(R.string.log_update_downloading, version))
        val c = URL(BASE + "PhotoBoothSony.apk").openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 60000
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            val expected = c.contentLengthLong
            val tmp = File(dir, "partial.apk")
            c.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it, 64 * 1024) } }
            if (expected > 0 && tmp.length() != expected) throw java.io.IOException(App.s(R.string.err_download_incomplete))
            tmp.renameTo(dest)
        } finally { c.disconnect() }
        return dest
    }

    private fun install(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("app.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out, 64 * 1024) }
                s.fsync(out)
            }
            val intent = Intent(ctx, UpdateReceiver::class.java).setAction(ACTION_STATUS)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getBroadcast(ctx, id, intent, flags).intentSender)
        }
    }
}

/** รับผลการติดตั้ง และเปิดแอปกลับมาหลังอัปเดตเสร็จ */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            AppUpdater.ACTION_STATUS -> {
                when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        // ครั้งแรก Android จะถามยืนยัน (และอาจให้เปิด "อนุญาตให้ติดตั้งแอปจากแหล่งนี้")
                        @Suppress("DEPRECATION")
                        val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                        confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { confirm?.let { ctx.startActivity(it) } }
                            .onFailure { BoothLog.log(App.s(R.string.log_update_confirm_fail, it.message ?: "")) }
                    }
                    PackageInstaller.STATUS_SUCCESS -> BoothLog.log(App.s(R.string.log_update_ok))
                    else -> BoothLog.log(App.s(R.string.log_update_fail, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""))
                }
            }
            Intent.ACTION_MY_PACKAGE_REPLACED -> runCatching {
                ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}
