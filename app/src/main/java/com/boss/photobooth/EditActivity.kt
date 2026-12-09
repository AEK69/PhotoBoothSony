package com.boss.photobooth

import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * แต่งรูปหลังถ่าย: ฟิลเตอร์, แสง, คอนทราสต์, ความสดของสี, โทนอุ่น/เย็น, หมุน, เปิด/ปิดกรอบ
 * กดบันทึก → สร้างรูปใหม่จากไฟล์ต้นฉบับของกล้อง (คมชัดเต็ม) เขียนทับรูปเดิมในแอป แล้วอัปขึ้น Drive ให้แขกโหลด
 */
class EditActivity : AppCompatActivity() {
    companion object { const val EXTRA_PATH = "path" }

    private lateinit var preview: ImageView
    private lateinit var busy: View
    private lateinit var swFrame: MaterialSwitch
    private lateinit var entryFile: File
    private lateinit var source: File
    /** ไม่มีไฟล์ต้นฉบับ (ถูกลบไปแล้ว) → แต่งจากรูปที่ใส่กรอบแล้ว ห้ามใส่กรอบซ้ำ */
    private var fromFramed = false

    private var filter = PhotoFilter.NONE
    private var adj = FrameProcessor.Adjust()
    private val sliders = mutableListOf<Pair<Slider, (Int) -> FrameProcessor.Adjust>>()

    private val worker = Executors.newSingleThreadExecutor()
    private val gen = AtomicInteger()
    @Volatile private var base: Bitmap? = null
    @Volatile private var baseRotate = -1
    /** ผลหาใบหน้า/ท่าทาง ของรูปพรีวิว (คำนวณครั้งเดียวต่อการหมุน) */
    @Volatile private var analysis: Beauty.Analysis? = null
    private var warnedNoPerson = false
    private var shown: Bitmap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_edit)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        val path = intent.getStringExtra(EXTRA_PATH) ?: run { finish(); return }
        entryFile = File(path)
        val orig = FrameProcessor.originalOf(this, entryFile)
        fromFramed = orig == null
        source = orig ?: entryFile

        preview = findViewById(R.id.preview)
        busy = findViewById(R.id.busy)
        swFrame = findViewById(R.id.swFrame)
        if (fromFramed) {
            swFrame.isChecked = false
            swFrame.isEnabled = false
            adj = adj.copy(frame = false)
            Toast.makeText(this, R.string.edit_no_original, Toast.LENGTH_LONG).show()
        } else {
            filter = Prefs.filter(this)
            adj = Prefs.defaultAdjust(this)
        }

        buildFilters()
        buildSliders()
        swFrame.setOnCheckedChangeListener { _, on -> adj = adj.copy(frame = on); render() }
        findViewById<View>(R.id.btnRotate).setOnClickListener { adj = adj.copy(rotate = (adj.rotate + 90) % 360); render() }
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnReset).setOnClickListener { reset() }
        findViewById<MaterialButton>(R.id.btnSave).setOnClickListener { save(it as MaterialButton) }
        findViewById<View>(R.id.btnDefault).setOnClickListener {
            Prefs.setFilter(this, filter)
            Prefs.setDefaultAdjust(this, adj)
            Toast.makeText(this, getString(R.string.edit_default_saved, filter.label), Toast.LENGTH_LONG).show()
        }
        render()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun buildFilters() {
        val group = findViewById<ChipGroup>(R.id.filters)
        PhotoFilter.values().forEach { f ->
            val chip = Chip(this).apply {
                id = View.generateViewId()
                text = f.label
                isCheckable = true
                isChecked = f == filter
                setOnClickListener { filter = f; render() }
            }
            group.addView(chip)
        }
    }

    private fun buildSliders() {
        val box = findViewById<LinearLayout>(R.id.sliders)
        fun add(label: Int, min: Float, max: Float, get: () -> Int, set: (Int) -> FrameProcessor.Adjust) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            val tv = TextView(this).apply {
                setText(label); setTextColor(0xFFFFFFFF.toInt()); textSize = 14f
                layoutParams = LinearLayout.LayoutParams((96 * resources.displayMetrics.density).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            val s = Slider(this).apply {
                valueFrom = min; valueTo = max; stepSize = 1f; value = get().toFloat()
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addOnChangeListener { _, v, fromUser -> if (fromUser) { adj = set(v.toInt()); render() } }
            }
            row.addView(tv); row.addView(s); box.addView(row)
            sliders.add(s to set)
        }
        add(R.string.edit_brightness, -100f, 100f, { adj.brightness }) { adj.copy(brightness = it) }
        add(R.string.edit_contrast, -50f, 50f, { adj.contrast }) { adj.copy(contrast = it) }
        add(R.string.edit_saturation, -100f, 100f, { adj.saturation }) { adj.copy(saturation = it) }
        add(R.string.edit_warmth, -50f, 50f, { adj.warmth }) { adj.copy(warmth = it) }
        box.addView(TextView(this).apply {
            setText(R.string.edit_beauty); setTextColor(0xFFFFC857.toInt()); textSize = 14f
            setPadding(0, (10 * resources.displayMetrics.density).toInt(), 0, 0)
        })
        add(R.string.edit_smooth, 0f, 100f, { adj.smooth }) { adj.copy(smooth = it) }
        add(R.string.edit_whiten, 0f, 100f, { adj.whiten }) { adj.copy(whiten = it) }
        add(R.string.edit_slim, 0f, 100f, { adj.slimArms }) { adj.copy(slimArms = it) }
    }

    private fun reset() {
        adj = FrameProcessor.Adjust(frame = !fromFramed)
        filter = if (fromFramed) PhotoFilter.NONE else Prefs.filter(this)
        sliders.forEach { it.first.value = 0f }
        swFrame.isChecked = adj.frame
        val group = findViewById<ChipGroup>(R.id.filters)
        for (i in 0 until group.childCount) (group.getChildAt(i) as Chip).isChecked = PhotoFilter.values()[i] == filter
        render()
    }

    /** พรีวิวขนาดเล็ก (เร็ว) · ทำบนเธรดแยก ข้ามงานเก่าถ้ามีการเปลี่ยนค่าใหม่แล้ว */
    private fun render() {
        val my = gen.incrementAndGet()
        val f = filter
        val a = adj
        busy.visibility = View.VISIBLE
        worker.execute {
            if (my != gen.get()) return@execute
            try {
                if (base == null || baseRotate != a.rotate) {
                    base?.recycle()
                    base = FrameProcessor.loadOriented(source, 1400, a.rotate)
                    baseRotate = a.rotate
                    analysis = null
                }
                if (a.beauty.active && analysis == null) {
                    analysis = runCatching { Beauty.analyze(base!!) }.getOrNull()
                    if (analysis?.empty != false && !warnedNoPerson) {
                        warnedNoPerson = true
                        runOnUiThread { Toast.makeText(this, R.string.edit_no_person, Toast.LENGTH_SHORT).show() }
                    }
                }
                if (my != gen.get()) return@execute
                val (out, _) = FrameProcessor.compose(this, base!!, f, a, analysis)
                runOnUiThread {
                    if (isDestroyed) { out.recycle(); return@runOnUiThread }
                    preview.setImageBitmap(out)
                    shown?.recycle()
                    shown = out
                    if (my == gen.get()) busy.visibility = View.GONE
                }
            } catch (e: Throwable) {
                runOnUiThread { busy.visibility = View.GONE; Toast.makeText(this, e.message ?: "error", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    private fun save(btn: MaterialButton) {
        btn.isEnabled = false
        busy.visibility = View.VISIBLE
        val f = filter
        val a = adj
        val ctx = applicationContext
        thread {
            try {
                val old = PhotoStore.find(ctx, entryFile.absolutePath)
                // เขียนทับรูปเดิม (ชื่อเดิม ลิงก์ในแอปเดิม) จากไฟล์ต้นฉบับขนาดเต็ม
                FrameProcessor.process(ctx, source, entryFile.parentFile!!, f, Prefs.maxEdge(ctx), a, entryFile)
                // ถ้าเคยอัปขึ้น Drive แล้ว: ลบรูปเก่าใน Drive แล้วอัปรูปที่แต่งใหม่แทน
                val oldId = old?.url?.let { Regex("/d/([A-Za-z0-9_-]+)").find(it)?.groupValues?.get(1) }
                if (oldId != null) runCatching { ScriptUpload.trash(Prefs.scriptUrl(ctx), Prefs.folderId(ctx), oldId) }
                PhotoStore.resetUpload(ctx, entryFile.absolutePath)
                FaceIndex.add(entryFile)
                val n = if (Links.driveWorks(ctx)) UploadWorker.enqueueSelected(ctx, listOf(entryFile.absolutePath)) else 0
                BoothLog.log(App.s(R.string.log_edited, entryFile.name))
                BoothLog.photo(entryFile)
                runOnUiThread {
                    Toast.makeText(this, if (n > 0) R.string.edit_saved_upload else R.string.edit_saved, Toast.LENGTH_SHORT).show()
                    setResult(RESULT_OK)
                    finish()
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    btn.isEnabled = true
                    busy.visibility = View.GONE
                    Toast.makeText(this, getString(R.string.edit_failed, e.message ?: ""), Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
