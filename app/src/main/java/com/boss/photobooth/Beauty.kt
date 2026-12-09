package com.boss.photobooth

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseDetector
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * บิวตี้เฉพาะส่วน (ทำในเครื่อง ไม่ส่งรูปออกไปไหน)
 *  - หน้าเนียน: เบลอเฉพาะผิวบนใบหน้า (ML Kit หาใบหน้า) โดยเก็บขอบตา/คิ้ว/ปากให้คม
 *  - ผิวขาว: ยกความสว่างเฉพาะส่วนที่เป็นสีผิวของคนในรูป
 *  - แขนเล็ก: หาตำแหน่งไหล่-ศอก-ข้อมือ (ML Kit Pose) แล้วบีบให้แขนเรียวเข้าหาแนวกระดูก
 */
data class Beauty(val smooth: Int = 0, val whiten: Int = 0, val slimArms: Int = 0) {
    val active get() = smooth > 0 || whiten > 0 || slimArms > 0

    /** ผลการวิเคราะห์รูป (พิกัด 0..1 ใช้ได้กับรูปเดียวกันทุกขนาด) */
    class Analysis(
        val faces: List<RectF>,
        val arms: List<List<PointF>>,
        val armRadius: Float,      // สัดส่วนของความกว้างรูป
        val people: List<RectF>,
        val mask: FloatArray, val mw: Int, val mh: Int, // ผิว (0..1)
    ) {
        val empty get() = faces.isEmpty() && arms.isEmpty()

        fun skin(nx: Float, ny: Float): Float {
            val x = nx * (mw - 1); val y = ny * (mh - 1)
            val x0 = x.toInt().coerceIn(0, mw - 1); val y0 = y.toInt().coerceIn(0, mh - 1)
            val x1 = min(x0 + 1, mw - 1); val y1 = min(y0 + 1, mh - 1)
            val fx = x - x0; val fy = y - y0
            val a = mask[y0 * mw + x0] * (1 - fx) + mask[y0 * mw + x1] * fx
            val b = mask[y1 * mw + x0] * (1 - fx) + mask[y1 * mw + x1] * fx
            return a * (1 - fy) + b * fy
        }
    }

    companion object {
        private var faceDet: FaceDetector? = null
        private var poseDet: PoseDetector? = null

        @Synchronized private fun faces(): FaceDetector = faceDet ?: FaceDetection.getClient(
            FaceDetectorOptions.Builder().setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE).setMinFaceSize(0.05f).build()
        ).also { faceDet = it }

        @Synchronized private fun pose(): PoseDetector = poseDet ?: PoseDetection.getClient(
            PoseDetectorOptions.Builder().setDetectorMode(PoseDetectorOptions.SINGLE_IMAGE_MODE).build()
        ).also { poseDet = it }

        /** วิเคราะห์ใบหน้า ท่าทาง และสีผิว จากรูปย่อ (ต้องเรียกบนเธรดเบื้องหลัง) */
        fun analyze(src: Bitmap): Analysis {
            val s = 1024f / max(src.width, src.height)
            val small = if (s < 1f) Bitmap.createScaledBitmap(src, (src.width * s).roundToInt(), (src.height * s).roundToInt(), true) else src
            val w = small.width.toFloat(); val h = small.height.toFloat()
            val img = InputImage.fromBitmap(small, 0)

            val faces = runCatching { Tasks.await(faces().process(img), 30, TimeUnit.SECONDS) }.getOrDefault(emptyList())
                .map { f -> val b = f.boundingBox; RectF(b.left / w, b.top / h, b.right / w, b.bottom / h) }

            val arms = ArrayList<List<PointF>>()
            var radius = 0f
            val people = ArrayList<RectF>()
            runCatching { Tasks.await(pose().process(img), 30, TimeUnit.SECONDS) }.getOrNull()?.let { p ->
                fun lm(t: Int) = p.getPoseLandmark(t)?.takeIf { it.inFrameLikelihood > 0.6f }?.position?.let { PointF(it.x / w, it.y / h) }
                val ls = lm(PoseLandmark.LEFT_SHOULDER); val rs = lm(PoseLandmark.RIGHT_SHOULDER)
                if (ls != null && rs != null) {
                    val sd = sqrt(((ls.x - rs.x) * w).let { it * it } + ((ls.y - rs.y) * h).let { it * it }) / w
                    radius = sd * 0.30f
                    for ((sh, el, wr) in listOf(
                        Triple(ls, PoseLandmark.LEFT_ELBOW, PoseLandmark.LEFT_WRIST),
                        Triple(rs, PoseLandmark.RIGHT_ELBOW, PoseLandmark.RIGHT_WRIST),
                    )) {
                        val e = lm(el) ?: continue
                        arms.add(listOfNotNull(sh, e, lm(wr)))
                    }
                }
                val pts = p.allPoseLandmarks.filter { it.inFrameLikelihood > 0.5f }.map { it.position }
                if (pts.size >= 6) {
                    val r = RectF(pts.minOf { it.x } / w, pts.minOf { it.y } / h, pts.maxOf { it.x } / w, pts.maxOf { it.y } / h)
                    r.inset(-r.width() * 0.15f, -r.height() * 0.1f)
                    people.add(r)
                }
            }
            // จากใบหน้า ประมาณบริเวณตัวคน (กว้าง ~3 เท่า ยาวลงมา ~7 เท่าของหน้า)
            faces.forEach { f ->
                people.add(RectF(f.centerX() - f.width() * 1.6f, f.top - f.height() * 0.3f, f.centerX() + f.width() * 1.6f, f.bottom + f.height() * 6f))
            }

            // ตารางผิว (YCbCr) ขนาดเล็ก แล้วเบลอให้ขอบนุ่ม
            val ms = 256f / max(small.width, small.height)
            val m = Bitmap.createScaledBitmap(small, max(2, (small.width * ms).roundToInt()), max(2, (small.height * ms).roundToInt()), true)
            val mw = m.width; val mh = m.height
            val px = IntArray(mw * mh); m.getPixels(px, 0, mw, 0, 0, mw, mh)
            if (m !== small) m.recycle()
            if (small !== src) small.recycle()
            var mask = FloatArray(mw * mh)
            for (i in px.indices) {
                val c = px[i]; val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
                val cb = 128 - 0.168736f * r - 0.331264f * g + 0.5f * b
                val cr = 128 + 0.5f * r - 0.418688f * g - 0.081312f * b
                val y = 0.299f * r + 0.587f * g + 0.114f * b
                val inCb = soft(cb, 77f, 127f, 6f); val inCr = soft(cr, 133f, 173f, 6f)
                val nx = (i % mw + 0.5f) / mw; val ny = (i / mw + 0.5f) / mh
                val near = if (people.any { it.contains(nx, ny) } || faces.any { it.contains(nx, ny) }) 1f else 0f
                mask[i] = inCb * inCr * near * (if (y < 40) 0f else 1f)
            }
            repeat(2) { mask = boxBlur(mask, mw, mh, 2) }
            return Analysis(faces, arms, radius, people, mask, mw, mh)
        }

        private fun soft(v: Float, lo: Float, hi: Float, edge: Float) =
            (min(v - lo, hi - v) / edge + 0.5f).coerceIn(0f, 1f)

        private fun boxBlur(a: FloatArray, w: Int, h: Int, r: Int): FloatArray {
            val t = FloatArray(a.size); val o = FloatArray(a.size)
            for (y in 0 until h) for (x in 0 until w) {
                var s = 0f; var n = 0
                for (k in -r..r) { val xx = x + k; if (xx in 0 until w) { s += a[y * w + xx]; n++ } }
                t[y * w + x] = s / n
            }
            for (y in 0 until h) for (x in 0 until w) {
                var s = 0f; var n = 0
                for (k in -r..r) { val yy = y + k; if (yy in 0 until h) { s += t[yy * w + x]; n++ } }
                o[y * w + x] = s / n
            }
            return o
        }
    }

    /** แต่งรูป [bmp] (ต้อง mutable) ตามค่าที่ตั้ง */
    fun apply(bmp: Bitmap, an: Analysis) {
        if (!active || an.empty) return
        if (slimArms > 0) slim(bmp, an)
        if (smooth > 0) smoothFaces(bmp, an)
        if (whiten > 0) whitenSkin(bmp, an)
    }

    // ---------- แขนเล็ก: บีบเข้าหาแนวไหล่-ศอก-ข้อมือ ----------
    private fun slim(bmp: Bitmap, an: Analysis) {
        val W = bmp.width; val H = bmp.height
        val R = an.armRadius * W
        if (R < 4f) return
        val k = slimArms / 100f * 0.32f
        for (arm in an.arms) {
            val p = arm.map { PointF(it.x * W, it.y * H) }
            val left = max(0, (p.minOf { it.x } - R).toInt()); val top = max(0, (p.minOf { it.y } - R).toInt())
            val right = min(W, (p.maxOf { it.x } + R).toInt() + 1); val bottom = min(H, (p.maxOf { it.y } + R).toInt() + 1)
            val rw = right - left; val rh = bottom - top
            if (rw < 4 || rh < 4) continue
            val src = IntArray(rw * rh); bmp.getPixels(src, 0, rw, left, top, rw, rh)
            val dst = src.copyOf()
            val seg0 = max(dist(p[0], p[1]), 1f)
            for (y in 0 until rh) for (x in 0 until rw) {
                val px = x + left + 0.5f; val py = y + top + 0.5f
                // จุดใกล้สุดบนเส้นแขน
                var bd = Float.MAX_VALUE; var qx = 0f; var qy = 0f; var along = 0f; var beyond = 0f
                var acc = 0f
                for (i in 0 until p.size - 1) {
                    val a = p[i]; val b = p[i + 1]
                    val dx = b.x - a.x; val dy = b.y - a.y; val L2 = dx * dx + dy * dy
                    if (L2 < 1f) continue
                    val tRaw = ((px - a.x) * dx + (py - a.y) * dy) / L2
                    val t = tRaw.coerceIn(0f, 1f)
                    val cx = a.x + dx * t; val cy = a.y + dy * t
                    val d = (px - cx) * (px - cx) + (py - cy) * (py - cy)
                    val L = sqrt(L2)
                    if (d < bd) {
                        bd = d; qx = cx; qy = cy; along = acc + t * L
                        beyond = if (i == p.size - 2 && tRaw > 1f) (tRaw - 1f) * L else 0f
                        if (i == 0 && tRaw < 0f) beyond = -tRaw * L + 1e6f // ก่อนไหล่ = ไม่แตะลำตัว
                    }
                    acc += L
                }
                val d = sqrt(bd)
                if (d >= R) continue
                // ค่อย ๆ เริ่มจากไหล่ (กันลำตัวเบี้ยว) และค่อย ๆ หมดหลังข้อมือ
                val start = smooth01(along / (seg0 * 0.25f))
                val end = 1f - (beyond / (R * 0.6f)).coerceIn(0f, 1f)
                val q = 1f - (d / R) * (d / R)
                val f = k * q * q * start * end
                if (f <= 0.001f) continue
                val sx = qx + (px - qx) * (1f + f) - left - 0.5f
                val sy = qy + (py - qy) * (1f + f) - top - 0.5f
                dst[y * rw + x] = sample(src, rw, rh, sx, sy)
            }
            bmp.setPixels(dst, 0, rw, left, top, rw, rh)
        }
    }

    // ---------- หน้าเนียน: เบลอผิวหน้า แต่เก็บขอบให้คม ----------
    private fun smoothFaces(bmp: Bitmap, an: Analysis) {
        val W = bmp.width; val H = bmp.height
        val k = smooth / 100f * 0.9f
        for (f in an.faces) {
            val fw = f.width() * W; val fh = f.height() * H
            val l = max(0, (f.left * W - fw * 0.15f).toInt()); val t = max(0, (f.top * H - fh * 0.25f).toInt())
            val r = min(W, (f.right * W + fw * 0.15f).toInt()); val b = min(H, (f.bottom * H + fh * 0.15f).toInt())
            val rw = r - l; val rh = b - t
            if (rw < 16 || rh < 16) continue
            val crop = Bitmap.createBitmap(bmp, l, t, rw, rh)
            val step = (fw / 22f).coerceIn(2f, 48f)
            val tiny = Bitmap.createScaledBitmap(crop, max(2, (rw / step).roundToInt()), max(2, (rh / step).roundToInt()), true)
            val blur = Bitmap.createScaledBitmap(tiny, rw, rh, true)
            tiny.recycle()
            val o = IntArray(rw * rh); crop.getPixels(o, 0, rw, 0, 0, rw, rh); crop.recycle()
            val bl = IntArray(rw * rh); blur.getPixels(bl, 0, rw, 0, 0, rw, rh); blur.recycle()
            val cx = f.centerX() * W; val cy = f.centerY() * H
            val ax = fw * 0.62f; val ay = fh * 0.72f
            for (y in 0 until rh) for (x in 0 until rw) {
                val gx = x + l; val gy = y + t
                val ex = (gx - cx) / ax; val ey = (gy - cy) / ay
                val ell = (1f - (ex * ex + ey * ey)).coerceIn(0f, 0.35f) / 0.35f // วงรีใบหน้า ขอบนุ่ม
                if (ell <= 0f) continue
                val m = ell * an.skin(gx.toFloat() / W, gy.toFloat() / H)
                if (m <= 0.01f) continue
                val i = y * rw + x
                val a = o[i]; val c = bl[i]
                val ar = (a shr 16) and 255; val ag = (a shr 8) and 255; val ab = a and 255
                val cr = (c shr 16) and 255; val cg = (c shr 8) and 255; val cb = c and 255
                // ต่างจากค่าเฉลี่ยมาก = ขอบ (ตา คิ้ว ปาก) → เบลอน้อย
                val diff = (kotlin.math.abs(ar - cr) + kotlin.math.abs(ag - cg) + kotlin.math.abs(ab - cb)) / 3f
                val keep = (1f - diff / 38f).coerceIn(0f, 1f)
                val w = k * m * keep
                o[i] = (a and -0x1000000) or
                    ((ar + (cr - ar) * w).toInt() shl 16) or ((ag + (cg - ag) * w).toInt() shl 8) or (ab + (cb - ab) * w).toInt()
            }
            bmp.setPixels(o, 0, rw, l, t, rw, rh)
        }
    }

    // ---------- ผิวขาว: เฉพาะสีผิวของคน ----------
    private fun whitenSkin(bmp: Bitmap, an: Analysis) {
        val W = bmp.width; val H = bmp.height
        val k = whiten / 100f
        if (an.people.isEmpty()) return
        val area = RectF(an.people.first()).apply { an.people.forEach { union(it) }; an.faces.forEach { union(it) } }
        val l = max(0, (area.left * W).toInt()); val t = max(0, (area.top * H).toInt())
        val r = min(W, (area.right * W).toInt()); val b = min(H, (area.bottom * H).toInt())
        val rw = r - l; if (rw <= 0 || b <= t) return
        val rows = max(1, 262144 / rw)
        val px = IntArray(rw * rows)
        var y = t
        while (y < b) {
            val n = min(rows, b - y)
            bmp.getPixels(px, 0, rw, l, y, rw, n)
            for (j in 0 until n) for (x in 0 until rw) {
                val m = an.skin((x + l).toFloat() / W, (y + j).toFloat() / H) * k
                if (m <= 0.01f) continue
                val i = j * rw + x
                val c = px[i]
                var cr = ((c shr 16) and 255).toFloat(); var cg = ((c shr 8) and 255).toFloat(); var cb = (c and 255).toFloat()
                val lum = 0.299f * cr + 0.587f * cg + 0.114f * cb
                // ลดความแดง/คล้ำ แล้วยกความสว่าง
                cr -= (cr - lum) * 0.25f * m; cg -= (cg - lum) * 0.12f * m; cb -= (cb - lum) * 0.05f * m
                cr += (255 - cr) * 0.30f * m; cg += (255 - cg) * 0.32f * m; cb += (255 - cb) * 0.33f * m
                px[i] = (c and -0x1000000) or (cr.toInt().coerceIn(0, 255) shl 16) or (cg.toInt().coerceIn(0, 255) shl 8) or cb.toInt().coerceIn(0, 255)
            }
            bmp.setPixels(px, 0, rw, l, y, rw, n)
            y += n
        }
    }

    private fun dist(a: PointF, b: PointF) = sqrt((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y))
    private fun smooth01(v: Float): Float { val t = v.coerceIn(0f, 1f); return t * t * (3 - 2 * t) }

    private fun sample(src: IntArray, w: Int, h: Int, x: Float, y: Float): Int {
        val xc = x.coerceIn(0f, w - 1.001f); val yc = y.coerceIn(0f, h - 1.001f)
        val x0 = xc.toInt(); val y0 = yc.toInt(); val fx = xc - x0; val fy = yc - y0
        val c00 = src[y0 * w + x0]; val c10 = src[y0 * w + x0 + 1]; val c01 = src[(y0 + 1) * w + x0]; val c11 = src[(y0 + 1) * w + x0 + 1]
        fun ch(s: Int): Int {
            val a = ((c00 shr s) and 255) * (1 - fx) + ((c10 shr s) and 255) * fx
            val b = ((c01 shr s) and 255) * (1 - fx) + ((c11 shr s) and 255) * fx
            return (a * (1 - fy) + b * fy).toInt()
        }
        return (c00 and -0x1000000) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}
