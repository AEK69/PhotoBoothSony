package com.boss.photobooth

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.button.MaterialButtonToggleGroup
import kotlin.concurrent.thread

/** เลือกลิงก์สำหรับ QR: Drive / คอม / มือถือ ตามโหมดที่ตั้งไว้และสถานะเน็ต */
object Links {
    /** local = ต้องต่อ Wi‑Fi วงเดียวกับบูธ */
    data class Link(val url: String, val local: Boolean)

    /** Drive ใช้งานได้จริง (เปิดใช้ + โฟลเดอร์ + ลิงก์ Apps Script) */
    fun driveWorks(c: Context) = Prefs.driveReady(c) && Prefs.scriptUrl(c).isNotBlank()

    fun forEntry(c: Context, e: PhotoStore.Entry): Link? {
        val local = (e.pcUrl ?: LocalServer.photoUrl(e))?.let { Link(it, true) }
        val drive = e.url?.let { Link(drivePage(c, it), false) }
        val online = NetMonitor.state != NetMonitor.State.NONE
        return when (Prefs.qrMode(c)) {
            "drive" -> drive
            "local" -> local
            else -> when {
                drive != null && online -> drive
                driveWorks(c) && online && e.queued -> null // กำลังอัปขึ้น Drive รอสักครู่
                else -> local
            }
        }
    }

    /** ใช้หน้าแกลเลอรีของสคริปต์ Google ได้ไหม (เปิดได้จากทุกเครือข่าย) */
    private fun webGallery(c: Context) =
        driveWorks(c) && Prefs.scriptGallery(c) && NetMonitor.state != NetMonitor.State.NONE && Prefs.qrMode(c) != "local"

    /** หน้ารูปสำหรับแขก (GitHub Pages, HTTPS) ดึงรายการรูปจากสคริปต์ Google ของเรา · ไม่มีแถบเตือนของ Apps Script */
    private const val GUEST_PAGE = "https://aek69.github.io/PhotoBoothSony/g/"

    private fun guestBase(c: Context): String? {
        val dep = Regex("/macros/s/([A-Za-z0-9_-]+)/").find(Prefs.scriptUrl(c))?.groupValues?.get(1) ?: return null
        val lang = Prefs.lang(c).ifBlank { "lo" }
        return "$GUEST_PAGE?s=$dep&l=$lang"
    }

    /** ลิงก์รูปบน Drive → หน้ารูปที่มีปุ่มบันทึกลงเครื่อง (ถ้าสคริปต์รองรับ) */
    private fun drivePage(c: Context, url: String): String {
        if (!Prefs.scriptGallery(c)) return url
        val id = Regex("/d/([A-Za-z0-9_-]+)").find(url)?.groupValues?.get(1) ?: return url
        return guestBase(c)?.let { "$it&id=$id" } ?: (Prefs.scriptUrl(c).trim() + "?id=" + id)
    }

    /**
     * หน้ารวมรูปทั้งหมดให้แขกเลือกเอง:
     * มีเน็ต + Drive → หน้าแกลเลอรีบน Google (เปิดได้ทุก Wi‑Fi / เน็ตมือถือ)
     * ไม่มีเน็ต → หน้าในมือถือ (ต้องต่อ Wi‑Fi เดียวกับบูธ)
     */
    fun gallery(c: Context): Link? =
        if (webGallery(c)) Link(guestBase(c) ?: Prefs.scriptUrl(c).trim(), false)
        else LocalServer.baseUrl()?.let { Link("$it/", true) }
}

/** QR เต็มจอ: สลับได้ระหว่าง "รูปนี้" กับ "ทุกรูป (แขกเลือกเอง)" */
object QrDialog {
    fun show(a: Activity, e: PhotoStore.Entry?) {
        val one = e?.let { Links.forEntry(a, it) }
        val all = Links.gallery(a)
        if (one == null && all == null) {
            Toast.makeText(a, a.getString(
                if (e == null) R.string.toast_no_photo
                else if (Links.driveWorks(a) || Prefs.pcReady(a)) R.string.toast_wait_upload
                else R.string.toast_setup_dest
            ), Toast.LENGTH_SHORT).show()
            return
        }
        val d = Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val v = a.layoutInflater.inflate(R.layout.dialog_qr, null)
        val group = v.findViewById<MaterialButtonToggleGroup>(R.id.qrWhich)
        val photo = v.findViewById<ImageView>(R.id.qrPhoto)
        if (e != null) thread {
            val b = Images.decode(if (e.thumb.exists()) e.thumb.path else e.path, 600)
            a.runOnUiThread { photo.setImageBitmap(b) }
        }

        fun render(link: Links.Link, isAll: Boolean) {
            v.findViewById<ImageView>(R.id.qrBig).setImageBitmap(Qr.make(link.url, 900))
            v.findViewById<TextView>(R.id.qrHint).setText(if (isAll) R.string.qr_hint_all else R.string.qr_hint_online)
            photo.visibility = if (isAll || e == null) View.GONE else View.VISIBLE
            v.findViewById<View>(R.id.qrLocalHint).visibility = if (link.local) View.VISIBLE else View.GONE
            val ssid = Prefs.wifiSsid(a)
            val box = v.findViewById<View>(R.id.wifiBox)
            if (link.local && ssid.isNotBlank()) {
                val pass = Prefs.wifiPass(a)
                box.visibility = View.VISIBLE
                v.findViewById<ImageView>(R.id.qrWifi).setImageBitmap(Qr.make(wifiQr(ssid, pass), 400))
                v.findViewById<TextView>(R.id.wifiInfo).text = a.getString(R.string.qr_wifi_info, ssid, pass.ifBlank { "-" })
            } else box.visibility = View.GONE
        }

        if (one != null && all != null) {
            group.visibility = View.VISIBLE
            group.check(R.id.qrOne)
            group.addOnButtonCheckedListener { _, id, checked ->
                if (checked) { if (id == R.id.qrAll) render(all, true) else render(one, false) }
            }
            render(one, false)
        } else {
            group.visibility = View.GONE
            if (one != null) render(one, false) else render(all!!, true)
        }
        v.findViewById<View>(R.id.btnClose).setOnClickListener { d.dismiss() }
        d.setContentView(v)
        d.show()
    }

    /** QR สำหรับต่อ Wi‑Fi อัตโนมัติ (กล้องมือถือ iPhone/Android สแกนแล้วต่อได้เลย) */
    fun wifiQr(ssid: String, pass: String): String {
        fun esc(s: String) = buildString { s.forEach { ch -> if (ch in "\\;,:\"") append('\\'); append(ch) } }
        return if (pass.isBlank()) "WIFI:T:nopass;S:${esc(ssid)};;" else "WIFI:T:WPA;S:${esc(ssid)};P:${esc(pass)};;"
    }
}
