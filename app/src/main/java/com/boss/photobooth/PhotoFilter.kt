package com.boss.photobooth

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import kotlin.random.Random

/** ฟิลเตอร์โทนสีที่เลือกได้ในแอป */
enum class PhotoFilter(val labelRes: Int) {
    NONE(R.string.filter_none),
    STREET(R.string.filter_street),
    BRIGHT_SKIN(R.string.filter_bright),
    WARM_FILM(R.string.filter_warm),
    MONO(R.string.filter_mono);

    val label: String get() = App.s(labelRes)

    /** ส่วนปรับสี ใช้ตอนวาดรูปจากกล้องลงภาพผลลัพธ์ */
    fun colorMatrix(): ColorMatrix? = when (this) {
        NONE -> null
        // สตรีต: สีหม่น คอนทราสต์สูงขึ้น ดำซีดแบบฟิล์ม เงาออกเขียวอมฟ้าเล็กน้อย
        STREET -> chain(
            saturation(0.72f),
            contrast(1.18f),
            fade(0.90f, 16f),
            tint(0.97f, 1.0f, 1.02f, 0f, 3f, 4f),
        )
        // ผิวขาวหน้าเนียน: สว่างขึ้น คอนทราสต์ลด สีอ่อนลง อมชมพูนิด ๆ
        BRIGHT_SKIN -> chain(
            contrast(0.92f, 20f),
            saturation(0.88f),
            tint(1.03f, 1.0f, 1.01f, 6f, 2f, 4f),
        )
        // ฟิล์มอุ่น: อมส้ม ดำซีด
        WARM_FILM -> chain(
            saturation(0.9f),
            tint(1.07f, 1.0f, 0.90f, 0f, 0f, 0f),
            fade(0.92f, 12f),
        )
        MONO -> chain(saturation(0f), contrast(1.12f))
    }

    /** เอฟเฟกต์ที่ทำหลังปรับสี เช่น ผิวเนียน (soft glow) และเกรนฟิล์ม */
    fun applyEffects(canvas: Canvas, image: Bitmap) {
        when (this) {
            BRIGHT_SKIN -> softGlow(canvas, image, alpha = 95)
            STREET -> grain(canvas, image.width, image.height, strength = 22)
            WARM_FILM -> grain(canvas, image.width, image.height, strength = 16)
            else -> {}
        }
    }

    companion object {
        private fun chain(vararg ms: ColorMatrix): ColorMatrix {
            val out = ColorMatrix()
            ms.forEach { out.postConcat(it) }
            return out
        }

        private fun saturation(s: Float) = ColorMatrix().apply { setSaturation(s) }

        private fun contrast(c: Float, brightness: Float = 0f): ColorMatrix {
            val t = 128f * (1f - c) + brightness
            return ColorMatrix(
                floatArrayOf(
                    c, 0f, 0f, 0f, t,
                    0f, c, 0f, 0f, t,
                    0f, 0f, c, 0f, t,
                    0f, 0f, 0f, 1f, 0f,
                )
            )
        }

        /** ลดช่วงสีแล้วยกดำขึ้น ทำให้ภาพดูซีดแบบฟิล์ม */
        private fun fade(scale: Float, lift: Float) = tint(scale, scale, scale, lift, lift, lift)

        private fun tint(r: Float, g: Float, b: Float, ro: Float, go: Float, bo: Float) = ColorMatrix(
            floatArrayOf(
                r, 0f, 0f, 0f, ro,
                0f, g, 0f, 0f, go,
                0f, 0f, b, 0f, bo,
                0f, 0f, 0f, 1f, 0f,
            )
        )

        /** ผิวเนียน: ย่อภาพให้เบลอแล้ววางทับแบบโปร่ง */
        private fun softGlow(canvas: Canvas, image: Bitmap, alpha: Int) {
            val small = Bitmap.createScaledBitmap(image, (image.width / 24).coerceAtLeast(1), (image.height / 24).coerceAtLeast(1), true)
            val mid = Bitmap.createScaledBitmap(small, (image.width / 6).coerceAtLeast(1), (image.height / 6).coerceAtLeast(1), true)
            small.recycle()
            val p = Paint(Paint.FILTER_BITMAP_FLAG).apply { this.alpha = alpha }
            canvas.drawBitmap(mid, null, Rect(0, 0, image.width, image.height), p)
            mid.recycle()
        }

        /** เกรนฟิล์มแบบเบา ๆ */
        private fun grain(canvas: Canvas, w: Int, h: Int, strength: Int) {
            val size = 256
            val px = IntArray(size * size)
            val rnd = Random(42)
            for (i in px.indices) {
                val v = rnd.nextInt(256)
                px[i] = (strength shl 24) or (v shl 16) or (v shl 8) or v
            }
            val noise = Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
            val p = Paint().apply { shader = BitmapShader(noise, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            noise.recycle()
        }
    }
}
