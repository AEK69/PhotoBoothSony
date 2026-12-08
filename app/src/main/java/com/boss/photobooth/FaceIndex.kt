package com.boss.photobooth

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import org.json.JSONArray
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.sqrt

/**
 * ค้นหารูปด้วยใบหน้า (ทำงานในมือถือทั้งหมด ไม่ต้องมีเน็ต)
 * 1) ML Kit หาใบหน้าในรูป  2) MobileFaceNet แปลงใบหน้าเป็นตัวเลข 128 ค่า  3) เทียบความเหมือน (cosine)
 * เก็บเฉพาะตัวเลขของใบหน้าในรูปบูธ (faces.json) · รูปเซลฟี่ที่ใช้ค้นหาไม่ถูกบันทึก
 */
object FaceIndex {
    /** ค่าความเหมือนขั้นต่ำที่ถือว่าเป็นคนเดียวกัน (0–1) */
    private const val THRESHOLD = 0.42f
    private const val SIZE = 112

    private lateinit var app: Context
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "face-index").apply { priority = Thread.MIN_PRIORITY } }
    private val data = HashMap<String, List<FloatArray>>() // id รูป -> ใบหน้าในรูป
    private var loaded = false
    private var interpreter: Interpreter? = null
    private var detector: FaceDetector? = null

    @Volatile var pendingCount = 0
        private set

    fun enabled(c: Context) = Prefs.faceSearch(c)

    fun init(c: Context) {
        app = c.applicationContext
        if (enabled(app)) indexMissing()
    }

    /** สแกนใบหน้าของรูปที่ยังไม่ได้สแกน (ทำเบื้องหลัง) */
    fun indexMissing() {
        worker.execute {
            ensureLoaded()
            val todo = PhotoStore.all(app).filter { synchronized(data) { it.id !in data } }
            pendingCount = todo.size
            for (e in todo) {
                if (!enabled(app)) break
                runCatching { indexOne(e) }.onFailure { android.util.Log.w("PhotoBooth", "face index ${e.id}", it) }
                pendingCount--
            }
            pendingCount = 0
            save()
        }
    }

    /** รูปใหม่จากกล้อง */
    fun add(f: File) {
        if (!enabled(app)) return
        worker.execute {
            ensureLoaded()
            PhotoStore.find(app, f.absolutePath)?.let { e -> runCatching { indexOne(e) }; save() }
        }
    }

    fun indexedCount(): Int = synchronized(data) { data.size }

    /**
     * หารูปที่มีหน้าคนในเซลฟี่ คืนรายการ id รูป (เรียงจากเหมือนมากไปน้อย)
     * null = ไม่เจอใบหน้าในเซลฟี่
     */
    fun search(selfie: Bitmap): List<String>? {
        run {
            ensureLoaded()
            val faces = detect(selfie)
            val face = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() } ?: return null
            val q = embed(selfie, face)
            // กล้องหน้ามักกลับซ้าย-ขวา: เทียบทั้งรูปปกติและรูปกลับด้าน เอาค่าที่เหมือนกว่า
            val mirror = Bitmap.createBitmap(selfie, 0, 0, selfie.width, selfie.height, Matrix().apply { preScale(-1f, 1f) }, true)
            val qm = detect(mirror).maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }?.let { embed(mirror, it) }
            val scored = synchronized(data) {
                data.mapNotNull { (id, list) ->
                    val best = list.maxOfOrNull { v -> max(dot(q, v), qm?.let { dot(it, v) } ?: -1f) } ?: return@mapNotNull null
                    if (best >= THRESHOLD) id to best else null
                }
            }
            val order = PhotoStore.all(app).map { it.id }.toSet()
            return scored.filter { it.first in order }.sortedByDescending { it.second }.map { it.first }
        }
    }

    // ---------- ภายใน ----------

    private fun indexOne(e: PhotoStore.Entry) {
        val bmp = Images.decode(e.path, 1600) ?: return
        val list = detect(bmp).filter { it.boundingBox.width() >= 40 }.map { embed(bmp, it) }
        bmp.recycle()
        synchronized(data) { data[e.id] = list }
    }

    private fun detect(b: Bitmap): List<Face> {
        val d = synchronized(this) { detector ?: FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .setMinFaceSize(0.04f)
                .build()
        ).also { detector = it } }
        return Tasks.await(d.process(InputImage.fromBitmap(b, 0)), 30, TimeUnit.SECONDS)
    }

    /** จัดใบหน้าให้ตาอยู่ตำแหน่งมาตรฐาน (แบบ ArcFace) ขนาด 112×112 แล้วแปลงเป็นตัวเลข */
    private fun embed(b: Bitmap, f: Face): FloatArray {
        val crop = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(crop)
        val re = f.getLandmark(FaceLandmark.RIGHT_EYE)?.position // ตาขวาของคนในรูป = ฝั่งซ้ายของภาพ
        val le = f.getLandmark(FaceLandmark.LEFT_EYE)?.position
        val m = Matrix()
        if (re != null && le != null) {
            val src = floatArrayOf(re.x, re.y, le.x, le.y)
            val dst = floatArrayOf(38.2946f, 51.6963f, 73.5318f, 51.5014f)
            m.setPolyToPoly(src, 0, dst, 0, 2)
        } else {
            val r: Rect = f.boundingBox
            val s = SIZE.toFloat() / max(r.width(), r.height())
            m.setTranslate(-r.left.toFloat(), -r.top.toFloat())
            m.postScale(s, s)
        }
        c.drawBitmap(b, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))

        val px = IntArray(SIZE * SIZE)
        crop.getPixels(px, 0, SIZE, 0, 0, SIZE, SIZE)
        crop.recycle()
        val buf = ByteBuffer.allocateDirect(4 * 3 * SIZE * SIZE).order(ByteOrder.nativeOrder())
        // รูปแบบ NCHW (แยกช่อง R, G, B) ค่า 0–1
        for (ch in 0 until 3) {
            val shift = 16 - ch * 8
            for (p in px) buf.putFloat(((p shr shift) and 0xFF) / 255f)
        }
        buf.rewind()
        val out = Array(2) { FloatArray(128) }
        synchronized(this) { model().runForMultipleInputsOutputs(arrayOf<Any>(buf, buf.duplicate()), mapOf<Int, Any>(0 to out)) }
        return normalize(out[0])
    }

    private fun model(): Interpreter = interpreter ?: run {
        val bytes = app.assets.open("face_recognizer.tflite").use { it.readBytes() }
        val bb = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes)
        bb.rewind()
        Interpreter(bb, Interpreter.Options().setNumThreads(2)).also { interpreter = it }
    }

    private fun normalize(v: FloatArray): FloatArray {
        val n = sqrt(v.fold(0f) { a, x -> a + x * x }).coerceAtLeast(1e-6f)
        return FloatArray(v.size) { v[it] / n }
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }

    // ---------- เก็บ/โหลด faces.json ----------

    private fun file() = File(app.filesDir, "faces.json")

    @Synchronized
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        runCatching {
            val o = JSONObject(file().readText())
            for (id in o.keys()) {
                val arr = o.getJSONArray(id)
                val list = (0 until arr.length()).map { i ->
                    val v = arr.getJSONArray(i)
                    FloatArray(v.length()) { k -> v.getDouble(k).toFloat() }
                }
                synchronized(data) { data[id] = list }
            }
        }
    }

    private fun save() {
        val keep = PhotoStore.all(app).map { it.id }.toSet()
        val o = JSONObject()
        synchronized(data) {
            data.keys.retainAll(keep)
            for ((id, list) in data) {
                val arr = JSONArray()
                list.forEach { v -> arr.put(JSONArray().apply { v.forEach { put(String.format(java.util.Locale.US, "%.4f", it).toDouble()) } }) }
                o.put(id, arr)
            }
        }
        runCatching { file().writeText(o.toString()) }
    }

    /** ล้างข้อมูลใบหน้าทั้งหมด (ตอนปิดฟีเจอร์) */
    fun clear() {
        worker.execute {
            synchronized(data) { data.clear() }
            file().delete()
        }
    }
}
