package com.boss.photobooth

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.android.gms.auth.GoogleAuthUtil
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** คิวอัปโหลด (Google Drive หรือคอม): ถ้าเน็ตหลุดจะลองใหม่เองจนกว่าจะสำเร็จ */
class UploadWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): Result {
        val path = inputData.getString(KEY_PATH) ?: return Result.failure()
        val file = File(path)
        if (!file.exists()) return Result.failure()
        if (runAttemptCount > 60) {
            BoothLog.log(App.s(R.string.log_upload_gave_up, file.name))
            PhotoStore.setQueued(applicationContext, path, false)
            return Result.failure()
        }
        return if (inputData.getString(KEY_TARGET) == TARGET_PC) toPc(file)
        else toDrive(file, inputData.getString(KEY_FOLDER) ?: return Result.failure())
    }

    private fun toPc(file: File): Result {
        val addr = Prefs.pcAddr(applicationContext)
        if (addr.isBlank()) return Result.failure()
        return try {
            val url = PcUpload.upload(addr, file)
            BoothLog.log(App.s(R.string.log_upload_pc_ok, file.name))
            if (url.isNotBlank()) {
                PhotoStore.setPcUrl(applicationContext, file.absolutePath, url)
                BoothLog.uploaded(file, url)
            }
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount % 5 == 0) BoothLog.log(App.s(R.string.log_pc_fail, e.message ?: ""))
            Result.retry()
        }
    }

    private fun toDrive(file: File, folderId: String): Result {
        val scriptUrl = Prefs.scriptUrl(applicationContext)
        if (scriptUrl.isNotBlank()) {
            return try {
                val id = ScriptUpload.upload(scriptUrl, file, folderId)
                BoothLog.log(App.s(R.string.log_upload_drive_ok, file.name, speed()))
                if (id.isNotBlank()) done(file, DriveApi.viewUrl(id))
                Result.success()
            } catch (e: ScriptUpload.ScriptError) {
                BoothLog.log(App.s(R.string.log_upload_fail_retry, file.name, e.message ?: ""))
                Result.retry()
            } catch (e: IOException) {
                BoothLog.log(App.s(R.string.log_net_retry, file.name, e.message ?: ""))
                Result.retry()
            }
        }

        val token = try {
            DriveApi.token(applicationContext)
        } catch (e: DriveApi.NeedsUserConsent) {
            BoothLog.log("⚠ ${e.message}")
            return Result.retry()
        } catch (e: Exception) {
            BoothLog.log(App.s(R.string.log_google_auth_retry, e.message ?: ""))
            return Result.retry()
        }

        return try {
            val t0 = System.currentTimeMillis()
            val (code, id) = DriveApi.upload(token, file, folderId)
            when {
                code in 200..299 -> {
                    NetMonitor.reportUpload(file.length(), System.currentTimeMillis() - t0)
                    BoothLog.log(App.s(R.string.log_upload_drive_ok, file.name, speed()))
                    if (!id.isNullOrBlank()) {
                        runCatching { DriveApi.makePublic(token, id) }
                        done(file, DriveApi.viewUrl(id))
                    }
                    Result.success()
                }
                code == 401 -> { runCatching { GoogleAuthUtil.clearToken(applicationContext, token) }; Result.retry() }
                code == 404 -> { BoothLog.log(App.s(R.string.log_drive_folder_404)); Result.failure() }
                code == 403 || code == 429 || code >= 500 -> Result.retry()
                else -> Result.failure()
            }
        } catch (e: IOException) {
            BoothLog.log(App.s(R.string.log_net_retry, file.name, e.message ?: ""))
            Result.retry()
        }
    }

    private fun speed(): String {
        val bps = NetMonitor.uploadBps
        return when {
            bps <= 0 -> "-"
            bps >= 1_000_000 -> String.format(java.util.Locale.US, "%.1f MB/s", bps / 1_000_000.0)
            else -> "${bps / 1000} KB/s"
        }
    }

    private fun done(file: File, url: String) {
        PhotoStore.setUrl(applicationContext, file.absolutePath, url)
        BoothLog.uploaded(file, url)
    }

    companion object {
        const val TAG = "upload"
        private const val KEY_PATH = "path"
        private const val KEY_FOLDER = "folder"
        private const val KEY_TARGET = "target"
        private const val TARGET_DRIVE = "drive"
        private const val TARGET_PC = "pc"

        /** ช่างภาพเลือกรูปเองจากหน้าคลังรูป (ข้ามรูปที่อัปแล้ว / อยู่ในคิวแล้ว) คืนจำนวนรูปที่เพิ่มเข้าคิว */
        fun enqueueSelected(ctx: Context, paths: Collection<String>): Int {
            val folder = Prefs.folderId(ctx)
            if (folder.isBlank()) return 0
            var n = 0
            for (p in paths) {
                val e = PhotoStore.find(ctx, p) ?: continue
                if (e.url != null || e.queued) continue
                enqueueDrive(ctx, e.file, folder)
                n++
            }
            return n
        }

        fun enqueueDrive(ctx: Context, file: File, folderId: String) {
            PhotoStore.setQueued(ctx, file.absolutePath, true)
            val req = OneTimeWorkRequestBuilder<UploadWorker>()
                .setInputData(workDataOf(KEY_PATH to file.absolutePath, KEY_FOLDER to folderId, KEY_TARGET to TARGET_DRIVE))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                .addTag(TAG)
                .build()
            WorkManager.getInstance(ctx).enqueue(req)
        }

        /** ส่งเข้าคอม: ไม่ต้องมีอินเทอร์เน็ต ขอแค่อยู่ Wi‑Fi วงเดียวกัน */
        fun enqueuePc(ctx: Context, file: File) {
            val req = OneTimeWorkRequestBuilder<UploadWorker>()
                .setInputData(workDataOf(KEY_PATH to file.absolutePath, KEY_TARGET to TARGET_PC))
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                .addTag(TAG)
                .build()
            WorkManager.getInstance(ctx).enqueue(req)
        }
    }
}
