package com.boss.photobooth

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import java.io.File
import java.util.concurrent.Executors

/** คลังรูปของช่างภาพ: แตะดูเต็มจอ/ซูม · กดค้างหรือปุ่ม "เลือก" เพื่อเลือกหลายรูปแล้วอัปขึ้น Drive */
class GalleryActivity : AppCompatActivity(), BoothLog.Listener {

    private lateinit var grid: RecyclerView
    private lateinit var title: TextView
    private lateinit var actionBar: View
    private lateinit var btnUploadSel: MaterialButton
    private var items: List<PhotoStore.Entry> = emptyList()
    private val selected = LinkedHashSet<String>()
    private var selecting = false
    private val cache = LruCache<String, Bitmap>(200)
    private val loader = Executors.newFixedThreadPool(3)
    /** ผลค้นหาใบหน้า (null = แสดงทุกรูป) */
    private var faceFilter: List<String>? = null
    private lateinit var faceBar: TextView

    private val takeSelfie = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.TakePicturePreview()) { bmp ->
        if (bmp != null) searchFace(bmp)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_gallery)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        grid = findViewById(R.id.grid)
        title = findViewById(R.id.title)
        actionBar = findViewById(R.id.actionBar)
        btnUploadSel = findViewById(R.id.btnUploadSel)

        // จำนวนคอลัมน์ตามความกว้างจอ (มือถือ 3, แนวนอน/แท็บเล็ตมากขึ้น)
        val dpW = resources.configuration.screenWidthDp
        grid.layoutManager = GridLayoutManager(this, (dpW / 120).coerceIn(3, 10))
        grid.adapter = adapter

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnSelect).setOnClickListener { setSelecting(!selecting) }
        findViewById<View>(R.id.btnCancel).setOnClickListener { setSelecting(false) }
        findViewById<View>(R.id.btnAll).setOnClickListener {
            val every = items.map { it.path }
            if (selected.containsAll(every) && every.isNotEmpty()) selected.clear() else selected.addAll(every)
            updateBar(); adapter.notifyDataSetChanged()
        }
        btnUploadSel.setOnClickListener { uploadSelected() }
        findViewById<View>(R.id.btnDelete).setOnClickListener { confirmDelete() }
        faceBar = findViewById(R.id.faceBar)
        faceBar.setOnClickListener { faceFilter = null; faceBar.visibility = View.GONE; reload() }
        val btnFace = findViewById<View>(R.id.btnFace)
        btnFace.visibility = if (FaceIndex.enabled(this)) View.VISIBLE else View.GONE
        btnFace.setOnClickListener { runCatching { takeSelfie.launch(null) } }

        val sw = findViewById<MaterialSwitch>(R.id.swAuto)
        sw.visibility = if (Prefs.driveReady(this)) View.VISIBLE else View.GONE
        sw.isChecked = Prefs.driveAuto(this)
        sw.setOnCheckedChangeListener { _, v -> Prefs.setDriveAuto(this, v) }
    }

    override fun onResume() {
        super.onResume(); BoothLog.addListener(this); reload()
        loader.execute { runCatching { if (DriveSync.run(this, 10_000) > 0) runOnUiThread { reload() } } }
    }
    override fun onPause() { BoothLog.removeListener(this); super.onPause() }
    override fun onDestroy() { loader.shutdownNow(); super.onDestroy() }
    override fun onLog(line: String) {}
    override fun onPhoto(file: File) = reload()
    override fun onUploaded(file: File, url: String) = reload()

    private fun searchFace(bmp: Bitmap) {
        faceBar.visibility = View.VISIBLE
        faceBar.text = getString(R.string.web_face_wait)
        Thread {
            val ids = runCatching { FaceIndex.search(bmp) }.getOrNull()
            runOnUiThread {
                faceFilter = ids ?: emptyList()
                faceBar.text = when {
                    ids == null -> getString(R.string.web_face_noface)
                    ids.isEmpty() -> getString(R.string.web_face_none)
                    else -> getString(R.string.web_face_found, ids.size)
                } + "   ✕ " + getString(R.string.web_face_clear)
                reload()
            }
        }.start()
    }

    private fun reload() {
        val all = PhotoStore.all(this)
        items = faceFilter?.let { f -> f.mapNotNull { id -> all.firstOrNull { it.id == id } } } ?: all
        title.text = getString(R.string.gallery_title, all.size, all.count { it.url != null })
        selected.retainAll(items.map { it.path }.toSet())
        updateBar()
        adapter.notifyDataSetChanged()
    }

    private fun setSelecting(on: Boolean) {
        selecting = on
        if (!on) selected.clear()
        updateBar()
        adapter.notifyDataSetChanged()
    }

    private fun updateBar() {
        actionBar.visibility = if (selecting) View.VISIBLE else View.GONE
        val toUpload = items.count { it.path in selected && it.url == null && !it.queued }
        btnUploadSel.text = getString(R.string.btn_upload_sel, toUpload)
        btnUploadSel.isEnabled = toUpload > 0
        findViewById<View>(R.id.btnDelete).isEnabled = selected.isNotEmpty()
    }

    private fun uploadSelected() {
        if (Prefs.folderId(this).isBlank()) {
            Toast.makeText(this, R.string.toast_setup_dest, Toast.LENGTH_SHORT).show(); return
        }
        val n = UploadWorker.enqueueSelected(this, items.filter { it.path in selected && it.url == null && !it.queued }.map { it.path })
        Toast.makeText(this, getString(R.string.toast_queued, n), Toast.LENGTH_SHORT).show()
        setSelecting(false)
        reload()
    }

    private fun open(e: PhotoStore.Entry) =
        startActivity(Intent(this, ViewerActivity::class.java).putExtra(ViewerActivity.EXTRA_PATH, e.path))

    private class Cell(val root: FrameLayout, val img: ImageView, val badge: TextView, val check: TextView) :
        RecyclerView.ViewHolder(root)

    private val adapter: RecyclerView.Adapter<Cell> = object : RecyclerView.Adapter<Cell>() {
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Cell {
            val dp = resources.displayMetrics.density
            val root = object : FrameLayout(parent.context) {
                override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, w) // ช่องสี่เหลี่ยมจัตุรัส
            }
            root.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins((3 * dp).toInt(), (3 * dp).toInt(), (3 * dp).toInt(), (3 * dp).toInt()) }
            root.background = ContextCompat.getDrawable(parent.context, R.drawable.bg_card)
            root.clipToOutline = true
            val img = ImageView(parent.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            root.addView(img, FrameLayout.LayoutParams(-1, -1))
            val badge = TextView(parent.context).apply {
                textSize = 12f
                setTextColor(0xFFFFFFFF.toInt())
                setBackgroundResource(R.drawable.bg_chip)
                setPadding((6 * dp).toInt(), (2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt())
            }
            root.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, (4 * dp).toInt(), (4 * dp).toInt()) })
            val check = TextView(parent.context).apply {
                textSize = 18f
                gravity = Gravity.CENTER
                setTextColor(0xFFFFFFFF.toInt())
            }
            root.addView(check, FrameLayout.LayoutParams(-1, -1))
            return Cell(root, img, badge, check)
        }

        override fun onBindViewHolder(h: Cell, pos: Int) {
            val e = items[pos]
            h.badge.text = when { e.url != null -> "☁✓"; e.queued -> "⏳"; else -> "📱" }
            val sel = e.path in selected
            h.check.text = if (selecting) (if (sel) "✓" else "") else ""
            h.check.setBackgroundColor(if (sel) 0x885C9DFF.toInt() else 0)
            h.img.tag = e.path
            val cached = cache.get(e.path)
            if (cached != null) h.img.setImageBitmap(cached) else {
                h.img.setImageDrawable(null)
                loader.execute {
                    val b = Images.decode(if (e.thumb.exists()) e.thumb.path else e.path, 300) ?: return@execute
                    cache.put(e.path, b)
                    runOnUiThread { if (h.img.tag == e.path) h.img.setImageBitmap(b) }
                }
            }
            h.root.setOnClickListener {
                if (selecting) toggle(e) else open(e)
            }
            h.root.setOnLongClickListener {
                if (!selecting) { selecting = true; updateBar(); notifyDataSetChanged() }
                toggle(e); true
            }
        }
    }

    private fun confirmDelete() {
        if (selected.isEmpty()) return
        val paths = selected.toList()
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.delete_title, paths.size))
            .setMessage(R.string.delete_msg)
            .setNegativeButton(R.string.btn_cancel, null)
            .setPositiveButton(R.string.btn_delete) { _, _ ->
                PhotoStore.delete(this, paths)
                Toast.makeText(this, getString(R.string.deleted, paths.size), Toast.LENGTH_SHORT).show()
                setSelecting(false)
                reload()
            }
            .show()
    }

    private fun toggle(e: PhotoStore.Entry) {
        if (!selected.add(e.path)) selected.remove(e.path)
        updateBar()
        adapter.notifyDataSetChanged()
    }
}
