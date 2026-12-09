package com.boss.photobooth

import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** ดูรูปเต็มจอ: ซูม, ปัดเปลี่ยนรูป, อัปรูปนี้ขึ้น Drive, เปิด QR */
class ViewerActivity : AppCompatActivity(), BoothLog.Listener {
    companion object { const val EXTRA_PATH = "path" }

    private lateinit var zoom: ZoomImageView
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var btnUpload: MaterialButton
    private lateinit var bars: List<View>
    private var path: String = ""
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_viewer)
        val top = findViewById<View>(R.id.topBar)
        val bottom = findViewById<View>(R.id.bottomBar)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val p = (8 * resources.displayMetrics.density).toInt()
            top.setPadding(b.left + p, b.top + p, b.right + p, p)
            bottom.setPadding(b.left + p, p, b.right + p, b.bottom + p)
            insets
        }
        zoom = findViewById(R.id.zoom)
        title = findViewById(R.id.title)
        status = findViewById(R.id.status)
        btnUpload = findViewById(R.id.btnUpload)
        bars = listOf(top, bottom)
        path = savedInstanceState?.getString(EXTRA_PATH) ?: intent.getStringExtra(EXTRA_PATH) ?: ""

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnQr).setOnClickListener { QrDialog.show(this, PhotoStore.find(this, path)) }
        btnUpload.setOnClickListener { upload() }
        findViewById<View>(R.id.btnEdit).setOnClickListener {
            startActivity(android.content.Intent(this, EditActivity::class.java).putExtra(EditActivity.EXTRA_PATH, path))
        }
        zoom.onTap = { val show = top.visibility != View.VISIBLE; bars.forEach { it.visibility = if (show) View.VISIBLE else View.GONE } }
        zoom.onSwipe = { dir -> step(dir) }
        load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(EXTRA_PATH, path)
    }

    override fun onResume() { super.onResume(); BoothLog.addListener(this); load() }
    override fun onPause() { BoothLog.removeListener(this); super.onPause() }
    override fun onLog(line: String) {}
    override fun onPhoto(file: File) {}
    override fun onUploaded(file: File, url: String) { if (file.absolutePath == path) refresh() }

    /** ปัดซ้าย = รูปถัดไป (เก่ากว่า), ปัดขวา = รูปก่อนหน้า (ใหม่กว่า) */
    private fun step(dir: Int) {
        val all = PhotoStore.all(this)
        val i = all.indexOfFirst { it.path == path }
        val next = all.getOrNull(i + dir) ?: return
        path = next.path
        load()
    }

    private fun load() {
        val p = path
        thread {
            val b = Images.decode(p, 3000)
            runOnUiThread { if (p == path) zoom.setImageBitmap(b) }
        }
        refresh()
    }

    private fun refresh() {
        val all = PhotoStore.all(this)
        val i = all.indexOfFirst { it.path == path }
        val e = all.getOrNull(i) ?: return
        title.text = "${i + 1}/${all.size} · ${fmt.format(Date(e.time))}"
        status.text = getString(when {
            e.url != null -> R.string.st_uploaded
            e.queued -> R.string.st_queued
            else -> R.string.st_local
        })
        btnUpload.isEnabled = e.url == null && !e.queued && Prefs.folderId(this).isNotBlank()
    }

    private fun upload() {
        val n = UploadWorker.enqueueSelected(this, listOf(path))
        Toast.makeText(this, if (n > 0) getString(R.string.toast_queued, n) else getString(R.string.toast_setup_dest), Toast.LENGTH_SHORT).show()
        refresh()
    }
}
