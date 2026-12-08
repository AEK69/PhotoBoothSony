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

/** คิวอัปโหลด: ถ้าเน็ตหลุดจะลองใหม่เองจนกว่าจะสำเร็จ */
class UploadWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): Result {
        val path = inputData.getString(KEY_PATH) ?: return Result.failure()
        val folderId = inputData.getString(KEY_FOLDER) ?: return Result.failure()
        val file = File(path)
        if (!file.exists()) return Result.failure()
        if (runAttemptCount > 60) {
            BoothLog.log("ยกเลิกอัปโหลด ${file.name} หลังลองหลายครั้ง")
            return Result.failure()
        }

        val scriptUrl = Prefs.scriptUrl(applicationContext)
        if (scriptUrl.isNotBlank()) {
            return try {
                val id = ScriptUpload.upload(scriptUrl, file, folderId)
                BoothLog.log("✅ อัปขึ้น Drive แล้ว: ${file.name}")
                if (id.isNotBlank()) done(file, DriveApi.viewUrl(id))
                Result.success()
            } catch (e: ScriptUpload.ScriptError) {
                BoothLog.log("⚠️ อัป ${file.name} ไม่ได้: ${e.message} (จะลองใหม่)")
                Result.retry()
            } catch (e: IOException) {
                BoothLog.log("เน็ตมีปัญหา จะลองอัป ${file.name} ใหม่ (${e.message})")
                Result.retry()
            }
        }

        val token = try {
            DriveApi.token(applicationContext)
        } catch (e: DriveApi.NeedsUserConsent) {
            BoothLog.log("⚠️ ${e.message}")
            return Result.retry()
        } catch (e: Exception) {
            BoothLog.log("ขอสิทธิ์ Google ไม่สำเร็จ จะลองใหม่: ${e.message}")
            return Result.retry()
        }

        return try {
            val (code, id) = DriveApi.upload(token, file, folderId)
            when {
                code in 200..299 -> {
                    BoothLog.log("✅ อัปขึ้น Drive แล้ว: ${file.name}")
                    if (!id.isNullOrBlank()) {
                        runCatching { DriveApi.makePublic(token, id) }
                        done(file, DriveApi.viewUrl(id))
                    }
                    Result.success()
                }
                code == 401 -> { runCatching { GoogleAuthUtil.clearToken(applicationContext, token) }; Result.retry() }
                code == 404 -> { BoothLog.log("ไม่พบโฟลเดอร์ใน Drive ตรวจลิงก์อีกครั้ง"); Result.failure() }
                code == 403 || code == 429 || code >= 500 -> Result.retry()
                else -> Result.failure()
            }
        } catch (e: IOException) {
            BoothLog.log("เน็ตมีปัญหา จะลองอัป ${file.name} ใหม่")
            Result.retry()
        }
    }

    private fun done(file: File, url: String) {
        PhotoStore.setUrl(applicationContext, file.absolutePath, url)
        BoothLog.uploaded(file, url)
    }

    companion object {
        private const val KEY_PATH = "path"
        private const val KEY_FOLDER = "folder"

        fun enqueue(ctx: Context, file: File, folderId: String) {
            val req = OneTimeWorkRequestBuilder<UploadWorker>()
                .setInputData(workDataOf(KEY_PATH to file.absolutePath, KEY_FOLDER to folderId))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(ctx).enqueue(req)
        }
    }
}
