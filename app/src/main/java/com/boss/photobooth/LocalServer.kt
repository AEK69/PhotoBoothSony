package com.boss.photobooth

import android.content.Context
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * เว็บเซิร์ฟเวอร์เล็ก ๆ ในมือถือ ให้แขกที่ต่อ Wi‑Fi วงเดียวกันเปิดดู/ดาวน์โหลดรูปได้ โดยไม่ต้องมีอินเทอร์เน็ต
 * http://<ip มือถือ>:8080/  → รูปทั้งหมด,  /p/<id> → หน้ารูปเดียวพร้อมปุ่มดาวน์โหลด
 */
object LocalServer {
    @Volatile var port = 0
        private set
    @Volatile private var socket: ServerSocket? = null
    private lateinit var app: Context
    private val pool = Executors.newFixedThreadPool(6)

    val running get() = socket?.isClosed == false

    @Synchronized
    fun ensure(c: Context) {
        app = c.applicationContext
        if (running) return
        for (p in listOf(8080, 8081, 8088)) {
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(p))
                socket = ss
                port = p
                thread(name = "web-accept", isDaemon = true) { loop(ss) }
                return
            } catch (e: IOException) { /* ลองพอร์ตถัดไป */ }
        }
    }

    /** IP ที่แขกเข้าถึงได้ (Wi‑Fi / ฮอตสปอต มาก่อน USB) */
    fun ip(): String? {
        val all = Net.localIpv4()
        return (all.firstOrNull { (n, _) -> n.startsWith("wlan") || n.startsWith("swlan") || n.startsWith("ap") }
            ?: all.firstOrNull())?.second
    }

    fun baseUrl(): String? {
        if (!running) return null
        val ip = ip() ?: return null
        return "http://$ip:$port"
    }

    fun photoUrl(e: PhotoStore.Entry): String? = baseUrl()?.let { "$it/p/${e.id}" }

    private fun loop(ss: ServerSocket) {
        while (!ss.isClosed) {
            try {
                val s = ss.accept()
                pool.execute { handle(s) }
            } catch (e: IOException) { if (ss.isClosed) break }
        }
    }

    private fun handle(s: Socket) {
        s.use { sock ->
            try {
                sock.soTimeout = 15000
                val r = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
                val first = r.readLine() ?: return
                while (true) { val h = r.readLine() ?: break; if (h.isEmpty()) break }
                val parts = first.split(' ')
                if (parts.size < 2) return
                val head = parts[0] == "HEAD"
                val path = URLDecoder.decode(parts[1].substringBefore('?'), "UTF-8")
                route(sock.getOutputStream(), path, head)
            } catch (_: Exception) {}
        }
    }

    private fun route(out: OutputStream, path: String, head: Boolean) {
        val seg = path.trim('/').split('/')
        val entry = { seg.getOrNull(1)?.let { PhotoStore.byId(app, it) } }
        when (seg[0]) {
            "" -> html(out, WebPages.gallery(PhotoStore.all(app).map { it.id }), head)
            "p" -> entry()?.let { html(out, WebPages.photo(it.id), head) } ?: notFound(out)
            "img" -> entry()?.let { file(out, it.file, null, head) } ?: notFound(out)
            "t" -> entry()?.let { file(out, if (it.thumb.exists()) it.thumb else it.file, null, head) } ?: notFound(out)
            "dl" -> entry()?.let { file(out, it.file, it.file.name, head) } ?: notFound(out)
            "ping" -> send(out, 200, "application/json", """{"ok":true,"app":"PhotoBoothPhone"}""".toByteArray(), head)
            else -> notFound(out)
        }
    }

    private fun html(out: OutputStream, body: String, head: Boolean) =
        send(out, 200, "text/html; charset=utf-8", body.toByteArray(Charsets.UTF_8), head)

    private fun notFound(out: OutputStream) =
        send(out, 404, "text/html; charset=utf-8", WebPages.message(App.s(R.string.web_not_found)).toByteArray(), false)

    private fun send(out: OutputStream, code: Int, type: String, body: ByteArray, head: Boolean) {
        val status = if (code == 200) "200 OK" else "404 Not Found"
        out.write(("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
                "Cache-Control: no-cache\r\nConnection: close\r\n\r\n").toByteArray())
        if (!head) out.write(body)
        out.flush()
    }

    private fun file(out: OutputStream, f: File, downloadName: String?, head: Boolean) {
        if (!f.exists()) return notFound(out)
        val disp = if (downloadName != null) "Content-Disposition: attachment; filename=\"$downloadName\"\r\n" else ""
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: ${f.length()}\r\n$disp" +
                "Cache-Control: max-age=86400\r\nConnection: close\r\n\r\n").toByteArray())
        if (!head) f.inputStream().use { it.copyTo(out, 256 * 1024) }
        out.flush()
    }
}

/** หน้าเว็บสำหรับแขก (รองรับมือถือ แท็บเล็ต โน้ตบุ๊ก) */
object WebPages {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun page(title: String, body: String) = """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>${esc(title)}</title><style>
body{margin:0;background:#101114;color:#f2f2f2;font-family:'Noto Sans Lao','Phetsarath OT',system-ui,sans-serif}
header{padding:16px 20px;font-size:20px;font-weight:700}main{padding:0 12px 32px;max-width:1200px;margin:auto}
.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(150px,1fr));gap:8px}
.grid a{display:block;aspect-ratio:1;border-radius:12px;overflow:hidden;background:#222}
.grid img{width:100%;height:100%;object-fit:cover}
.one{display:flex;flex-direction:column;align-items:center;gap:16px}
.one img{max-width:100%;max-height:72vh;border-radius:12px}
.btn{display:block;width:100%;max-width:420px;text-align:center;padding:16px;border-radius:14px;background:#3ddc84;color:#06210f;
font-size:19px;font-weight:700;text-decoration:none}.btn.alt{background:#2a2c33;color:#f2f2f2}
.hint{color:#9aa0a6;font-size:14px;text-align:center}
@media(orientation:landscape) and (min-width:800px){.one{flex-direction:row;align-items:flex-start;justify-content:center}
.one img{max-height:86vh;max-width:70%}.side{display:flex;flex-direction:column;gap:12px;width:300px}}
</style></head><body>$body</body></html>"""

    fun gallery(ids: List<String>): String {
        val items = ids.joinToString("") { val i = esc(it); """<a href="/p/$i"><img loading="lazy" src="/t/$i" alt=""></a>""" }
        val inner = if (ids.isEmpty()) """<p class="hint">${esc(App.s(R.string.web_empty))}</p>""" else """<div class="grid">$items</div>"""
        return page(App.s(R.string.web_title),
            """<header>📷 ${esc(App.s(R.string.web_title))} · ${esc(App.s(R.string.web_count, ids.size))}</header><main>$inner</main>""")
    }

    fun photo(id: String): String {
        val i = esc(id)
        return page(App.s(R.string.web_title), """<header>📷 ${esc(App.s(R.string.web_title))}</header><main><div class="one">
<img src="/img/$i" alt=""><div class="side" style="width:100%;display:flex;flex-direction:column;align-items:center;gap:12px">
<a class="btn" href="/dl/$i" download>${esc(App.s(R.string.web_download))}</a>
<a class="btn alt" href="/">${esc(App.s(R.string.web_all))}</a>
<p class="hint">${esc(App.s(R.string.web_save_hint))}</p></div></div></main>""")
    }

    fun message(text: String) = page(text, """<header>${esc(text)}</header><main><a class="btn alt" href="/">←</a></main>""")
}
