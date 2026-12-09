package com.boss.photobooth

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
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

    /** ค่าปรับแต่งรูป (หน้าแต่งรูป) · ค่าเริ่มต้น = ไม่ปรับ */
    data class Adjust(
        val brightness: Int = 0,   // -100..100
        val contrast: Int = 0,     // -50..50
        val saturation: Int = 0,   // -100..100
        val warmth: Int = 0,       // -50..50
        val rotate: Int = 0,       // หมุนเพิ่ม 0/90/180/270
        val frame: Boolean = true, // ใส่กรอบ
        val smooth: Int = 0,       // หน้าเนียน 0..100
        val whiten: Int = 0,       // ผิวขาว 0..100
        val slimArms: Int = 0,     // แขนเล็ก 0..100
    ) {
        val beauty get() = Beauty(smooth, whiten, slimArms)

        fun matrix(): ColorMatrix? {
            if (brightness == 0 && contrast == 0 && saturation == 0 && warmth == 0) return null
            val m = ColorMatrix()
            if (saturation != 0) m.postConcat(ColorMatrix().apply { setSaturation(1f + saturation / 100f) })
            if (contrast != 0) {
                val k = 1f + contrast / 100f
                val t = 128f * (1f - k)
                m.postConcat(ColorMatrix(floatArrayOf(k, 0f, 0f, 0f, t, 0f, k, 0f, 0f, t, 0f, 0f, k, 0f, t, 0f, 0f, 0f, 1f, 0f)))
            }
            if (warmth != 0) {
                val w = warmth / 250f
                m.postConcat(ColorMatrix(floatArrayOf(1f + w, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f - w, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
            }
            if (brightness != 0) {
                val b = brightness * 1.1f
                m.postConcat(ColorMatrix(floatArrayOf(1f, 0f, 0f, 0f, b, 0f, 1f, 0f, 0f, b, 0f, 0f, 1f, 0f, b, 0f, 0f, 0f, 1f, 0f)))
            }
            return m
        }
    }

    /**
     * ใส่ฟิลเตอร์/ปรับแต่ง/กรอบ แล้วบันทึก JPEG
     * [outFile] = เขียนทับไฟล์เดิม (ตอนแต่งรูป) · null = สร้างไฟล์ใหม่ตามเวลา
     */
    fun process(
        context: Context, input: File, outDir: File, filter: PhotoFilter, maxLongEdge: Int,
        adjust: Adjust = Adjust(), outFile: File? = null,
    ): Output {
        return try {
            render(context, input, outDir, filter, maxLongEdge, adjust, outFile)
        } catch (oom: OutOfMemoryError) {
            // เครื่องแรมไม่พอสำหรับไฟล์เต็ม ลองใหม่ที่ด้านยาว 4000 พิกเซล
            System.gc()
            BoothLog.log(App.s(R.string.log_low_mem))
            render(context, input, outDir, filter, 4000, adjust, outFile)
        }
    }

    /** อ่านรูปจากกล้อง ย่อ และหมุนตาม EXIF (+ หมุนเพิ่ม) */
    fun loadOriented(input: File, maxLongEdge: Int, extraRotate: Int = 0): Bitmap {
        val exif = ExifInterface(input.absolutePath)
        val rotation = (when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270
            else -> 0
        } + extraRotate) % 360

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
        if (rotation == 0 && scale == 1f) return src
        val sideways = rotation == 90 || rotation == 270
        val outW = ((if (sideways) src.height else src.width) * scale).roundToInt()
        val outH = ((if (sideways) src.width else src.height) * scale).roundToInt()
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val m = Matrix().apply {
            postScale(scale, scale)
            postRotate(rotation.toFloat())
            val r = RectF(0f, 0f, src.width.toFloat(), src.height.toFloat())
            mapRect(r)
            postTranslate(-r.left, -r.top)
        }
        Canvas(out).drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        src.recycle()
        return out
    }

    /** วาดรูปพร้อมฟิลเตอร์ + ปรับแต่ง + กรอบ ลงภาพใหม่ (ไม่แตะ [base]) · คืน (ภาพ, ใส่กรอบไหม) */
    fun compose(
        context: Context, base: Bitmap, filter: PhotoFilter, adjust: Adjust, analysis: Beauty.Analysis? = null,
    ): Pair<Bitmap, Boolean> {
        val outW = base.width; val outH = base.height
        // บิวตี้เฉพาะส่วน (หน้า/ผิว/แขน) ทำบนสำเนาก่อนใส่สี
        var src = base
        val beauty = adjust.beauty
        if (beauty.active) {
            runCatching {
                val an = analysis ?: Beauty.analyze(base)
                if (!an.empty) {
                    val copy = base.copy(Bitmap.Config.ARGB_8888, true)
                    beauty.apply(copy, an)
                    src = copy
                }
            }
        }
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val cm = filter.colorMatrix()?.let { ColorMatrix(it) }
        val am = adjust.matrix()
        val total = when {
            cm != null && am != null -> cm.apply { postConcat(am) }
            else -> cm ?: am
        }
        total?.let { paint.colorFilter = ColorMatrixColorFilter(it) }
        canvas.drawBitmap(src, 0f, 0f, paint)
        if (src !== base) src.recycle()
        filter.curves()?.apply(out)
        filter.applyEffects(canvas, out)

        var framed = false
        if (adjust.frame) {
            val ff = frameFile(context, outW >= outH)
            if (ff.exists()) {
                decodeFrame(ff, max(outW, outH))?.let { frame ->
                    canvas.drawBitmap(frame, null, Rect(0, 0, outW, outH), Paint(Paint.FILTER_BITMAP_FLAG))
                    frame.recycle()
                    framed = true
                }
            }
        }
        return out to framed
    }

    private fun render(
        context: Context, input: File, outDir: File, filter: PhotoFilter, maxLongEdge: Int,
        adjust: Adjust, target: File?,
    ): Output {
        val exif = ExifInterface(input.absolutePath)
        val base = loadOriented(input, maxLongEdge, adjust.rotate)
        val (out, framed) = try { compose(context, base, filter, adjust) } finally { base.recycle() }
        val outW = out.width; val outH = out.height
        val landscape = outW >= outH

        outDir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = target ?: File(outDir, "${stamp}_${input.nameWithoutExtension}.jpg")
        val tmp = File(outFile.parentFile, ".tmp_" + outFile.name)
        FileOutputStream(tmp).buffered(256 * 1024).use { out.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        if (!tmp.renameTo(outFile)) { outFile.delete(); tmp.renameTo(outFile) }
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

    /** หาไฟล์ต้นฉบับจากกล้องของรูปที่ใส่กรอบแล้ว (ชื่อ 20261209_093714_DSC01619.jpg → incoming/DSC01619.JPG) */
    fun originalOf(c: Context, framed: File): File? {
        val base = framed.nameWithoutExtension.let { n -> if (n.length > 16 && n[8] == '_' && n[15] == '_') n.substring(16) else return null }
        val root = File(c.getExternalFilesDir(null), "incoming")
        return root.walkTopDown().maxDepth(4).firstOrNull {
            it.isFile && it.nameWithoutExtension.equals(base, true) && it.extension.lowercase() in setOf("jpg", "jpeg")
        }
    }

    /** กรอบสำเร็จรูปใน assets/frames (p_* = แนวตั้ง, l_* = แนวนอน) */
    fun presets(c: Context): List<String> =
        (c.assets.list("frames") ?: emptyArray()).filter { it.endsWith(".png") || it.endsWith(".webp") }.sorted()

    fun usePreset(c: Context, name: String) {
        val landscape = name.startsWith("l_")
        c.assets.open("frames/$name").use { input -> frameFile(c, landscape).outputStream().use { input.copyTo(it) } }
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
