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
    KOREAN(R.string.filter_korean),
    JAPAN(R.string.filter_japan),
    FILM(R.string.filter_film),
    CINEMATIC(R.string.filter_cinematic),
    PASTEL(R.string.filter_pastel),
    VIVID(R.string.filter_vivid),
    MOODY(R.string.filter_moody),
    VINTAGE(R.string.filter_vintage),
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
        // เกาหลีใส: สว่าง นุ่ม อมชมพูเย็นนิด ๆ
        KOREAN -> chain(contrast(0.9f, 16f), saturation(0.9f), tint(0.99f, 1.0f, 1.03f, 5f, 4f, 9f))
        // ญี่ปุ่นละมุน: โปร่ง ซีด เงาอมเขียวฟ้า สีอ่อน
        JAPAN -> chain(saturation(0.8f), tint(0.97f, 1.0f, 1.0f, 0f, 4f, 6f))
        FILM -> saturation(0.95f)
        CINEMATIC -> chain(contrast(1.08f), saturation(1.05f))
        // พาสเทล: สว่าง คอนทราสต์ต่ำ สีอ่อนหวาน
        PASTEL -> chain(contrast(0.8f, 28f), saturation(0.75f), tint(1.02f, 1.0f, 1.03f, 4f, 0f, 6f))
        VIVID -> chain(saturation(1.3f), contrast(1.12f))
        MOODY -> chain(saturation(0.7f), tint(0.96f, 1.0f, 0.97f, 0f, 6f, 2f))
        // วินเทจ: ออกน้ำตาลอมเหลือง ดำซีด
        VINTAGE -> chain(saturation(0.6f), tint(1.08f, 1.0f, 0.85f, 12f, 8f, 0f), fade(0.9f, 14f))
    }

    /** เส้นโค้งโทนสี (แบบแอปแต่งรูปทั่วไป) ใช้หลังปรับสี · null = ไม่ใช้ */
    fun curves(): Curves? = when (this) {
        KOREAN -> Curves(master = pts(0, 18, 64, 80, 128, 150, 192, 214, 255, 250))
        JAPAN -> Curves(master = pts(0, 32, 128, 142, 255, 244), g = pts(0, 6, 255, 255), b = pts(0, 12, 255, 246))
        FILM -> Curves(
            master = pts(0, 20, 60, 54, 128, 132, 196, 206, 255, 244),
            r = pts(0, 8, 128, 134, 255, 255), b = pts(0, 26, 128, 122, 255, 228),
        )
        // ฟ้า-ส้ม แบบหนัง: เงาอมฟ้า ไฮไลต์อมส้ม
        CINEMATIC -> Curves(
            master = pts(0, 10, 64, 56, 128, 128, 192, 200, 255, 248),
            r = pts(0, 0, 64, 52, 128, 132, 192, 208, 255, 255),
            g = pts(0, 8, 128, 128, 255, 246),
            b = pts(0, 34, 64, 82, 128, 126, 192, 166, 255, 218),
        )
        MOODY -> Curves(master = pts(0, 26, 90, 80, 128, 116, 255, 224))
        VIVID -> Curves(master = pts(0, 0, 64, 58, 128, 130, 192, 200, 255, 255))
        else -> null
    }

    /** เอฟเฟกต์ที่ทำหลังปรับสี เช่น ผิวเนียน (soft glow) และเกรนฟิล์ม */
    fun applyEffects(canvas: Canvas, image: Bitmap) {
        when (this) {
            BRIGHT_SKIN -> softGlow(canvas, image, alpha = 95)
            FILM -> grain(canvas, image.width, image.height, strength = 18)
            VINTAGE -> grain(canvas, image.width, image.height, strength = 22)
            JAPAN -> softGlow(canvas, image, alpha = 40)
            STREET -> grain(canvas, image.width, image.height, strength = 22)
            WARM_FILM -> grain(canvas, image.width, image.height, strength = 16)
            else -> {}
        }
    }

    /** ตารางสีต่อช่อง (r,g,b ผ่าน master ก่อน) */
    class Curves(master: IntArray? = null, r: IntArray? = null, g: IntArray? = null, b: IntArray? = null) {
        private val m = lut(master)
        val lr = compose(m, lut(r)); val lg = compose(m, lut(g)); val lb = compose(m, lut(b))
        private fun compose(a: IntArray, b: IntArray) = IntArray(256) { b[a[it]] }

        /** ใส่เส้นโค้งให้ทั้งภาพ (ทีละแถบ ไม่กินแรม) */
        fun apply(bmp: Bitmap) {
            val w = bmp.width; val h = bmp.height
            val rows = maxOf(1, 262144 / w)
            val px = IntArray(w * rows)
            var y = 0
            while (y < h) {
                val n = minOf(rows, h - y)
                bmp.getPixels(px, 0, w, 0, y, w, n)
                for (i in 0 until w * n) {
                    val c = px[i]
                    px[i] = (c and -0x1000000) or (lr[(c shr 16) and 255] shl 16) or (lg[(c shr 8) and 255] shl 8) or lb[c and 255]
                }
                bmp.setPixels(px, 0, w, 0, y, w, n)
                y += n
            }
        }

        companion object {
            /** จุดควบคุม → ตาราง 256 ค่า (ลากเส้นต่อจุดแบบนุ่ม) */
            fun lut(p: IntArray?): IntArray {
                if (p == null) return IntArray(256) { it }
                val out = IntArray(256)
                var k = 0
                for (x in 0..255) {
                    while (k < p.size / 2 - 2 && x > p[2 * (k + 1)]) k++
                    val x0 = p[2 * k]; val y0 = p[2 * k + 1]; val x1 = p[2 * k + 2]; val y1 = p[2 * k + 3]
                    val t = ((x - x0).toFloat() / (x1 - x0)).coerceIn(0f, 1f)
                    val st = t * t * (3 - 2 * t) * 0.5f + t * 0.5f // ครึ่งเส้นตรง ครึ่ง smoothstep
                    out[x] = (y0 + (y1 - y0) * st).toInt().coerceIn(0, 255)
                }
                return out
            }
        }
    }

    companion object {
        private fun pts(vararg v: Int) = v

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
