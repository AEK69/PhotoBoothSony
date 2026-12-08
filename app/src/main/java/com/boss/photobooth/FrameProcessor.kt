package com.boss.photobooth

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** หมุนรูปตาม EXIF, ใส่ฟิลเตอร์, ใส่กรอบตามแนวรูป แล้วบันทึกเป็น JPEG */
object FrameProcessor {
    const val FRAME_LANDSCAPE = "frame_landscape.png"
    const val FRAME_PORTRAIT = "frame_portrait.png"

    data class Output(val file: File, val landscape: Boolean, val framed: Boolean)

    fun frameFile(c: Context, landscape: Boolean) =
        File(c.filesDir, if (landscape) FRAME_LANDSCAPE else FRAME_PORTRAIT)

    fun process(context: Context, input: File, outDir: File, filter: PhotoFilter, maxLongEdge: Int): Output {
        return try {
            render(context, input, outDir, filter, maxLongEdge)
        } catch (oom: OutOfMemoryError) {
            // เครื่องแรมไม่พอสำหรับไฟล์เต็ม ลองใหม่ที่ด้านยาว 4000 พิกเซล
            System.gc()
            BoothLog.log(App.s(R.string.log_low_mem))
            render(context, input, outDir, filter, 4000)
        }
    }

    private fun render(context: Context, input: File, outDir: File, filter: PhotoFilter, maxLongEdge: Int): Output {
        val exif = ExifInterface(input.absolutePath)
        val rotation = when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270
            else -> 0
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(input.absolutePath, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { App.s(R.string.err_read_image) }
        val srcLong = max(bounds.outWidth, bounds.outHeight)
        val target = if (maxLongEdge <= 0) srcLong else min(maxLongEdge, srcLong)
        var sample = 1
        while (srcLong / (sample * 2) >= target) sample *= 2

        val src = BitmapFactory.decodeFile(
            input.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        ) ?: error(App.s(R.string.err_decode_image))

        val scale = target.toFloat() / max(src.width, src.height)
        val sideways = rotation == 90 || rotation == 270
        val outW = ((if (sideways) src.height else src.width) * scale).roundToInt()
        val outH = ((if (sideways) src.width else src.height) * scale).roundToInt()

        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val m = Matrix().apply {
            postScale(scale, scale)
            postRotate(rotation.toFloat())
            val r = RectF(0f, 0f, src.width.toFloat(), src.height.toFloat())
            mapRect(r)
            postTranslate(-r.left, -r.top)
        }
        val photoPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        filter.colorMatrix()?.let { photoPaint.colorFilter = ColorMatrixColorFilter(it) }
        canvas.drawBitmap(src, m, photoPaint)
        src.recycle()

        filter.applyEffects(canvas, out)

        // เลือกกรอบตามแนวรูป: กว้าง >= สูง = แนวนอน
        val landscape = outW >= outH
        var framed = false
        val ff = frameFile(context, landscape)
        if (ff.exists()) {
            val frame = decodeFrame(ff, max(outW, outH))
            if (frame != null) {
                canvas.drawBitmap(frame, null, Rect(0, 0, outW, outH), Paint(Paint.FILTER_BITMAP_FLAG))
                frame.recycle()
                framed = true
            }
        }

        outDir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(outDir, "${stamp}_${input.nameWithoutExtension}.jpg")
        FileOutputStream(outFile).buffered(256 * 1024).use { out.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        // รูปย่อสำหรับหน้าเว็บ / แถบรูปก่อนหน้า (โหลดเร็ว)
        runCatching {
            val ts = 480f / max(outW, outH)
            val t = Bitmap.createScaledBitmap(out, (outW * ts).roundToInt(), (outH * ts).roundToInt(), true)
            val tf = PhotoStore.thumbOf(outFile)
            tf.parentFile?.mkdirs()
            FileOutputStream(tf).use { t.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            t.recycle()
        }
        out.recycle()

        // เก็บวันที่ถ่ายเดิมไว้ในไฟล์ใหม่
        runCatching {
            val dt = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            if (dt != null) {
                ExifInterface(outFile.absolutePath).apply {
                    setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, dt)
                    exif.getAttribute(ExifInterface.TAG_MODEL)?.let { setAttribute(ExifInterface.TAG_MODEL, it) }
                    saveAttributes()
                }
            }
        }
        return Output(outFile, landscape, framed)
    }

    private fun decodeFrame(f: File, targetLong: Int): Bitmap? {
        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, b)
        if (b.outWidth <= 0) return null
        val long = max(b.outWidth, b.outHeight)
        var sample = 1
        while (long / (sample * 2) >= targetLong) sample *= 2
        return BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
