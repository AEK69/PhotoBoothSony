package com.boss.photobooth

import android.content.Context
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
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

    /** อ่านทีละบรรทัดจาก stream ดิบ (ต้องอ่าน body ต่อได้ จึงไม่ใช้ BufferedReader) */
    private fun readLine(i: java.io.InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = i.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length > 8192) return null
            sb.append(c.toChar())
        }
    }

    private fun handle(s: Socket) {
        s.use { sock ->
            try {
                sock.soTimeout = 20000
                sock.sendBufferSize = 512 * 1024
                val input = java.io.BufferedInputStream(sock.getInputStream(), 64 * 1024)
                val first = readLine(input) ?: return
                var length = 0
                while (true) {
                    val h = readLine(input) ?: break
                    if (h.isEmpty()) break
                    if (h.startsWith("Content-Length:", true)) length = h.substringAfter(':').trim().toIntOrNull() ?: 0
                }
                val parts = first.split(' ')
                if (parts.size < 2) return
                val method = parts[0]
                val head = method == "HEAD"
                val raw = parts[1]
                val path = URLDecoder.decode(raw.substringBefore('?'), "UTF-8")
                val query = raw.substringAfter('?', "").split('&').filter { it.contains('=') }
                    .associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
                val out = BufferedOutputStream(sock.getOutputStream(), 256 * 1024)
                if (method == "POST" && path == "/face") {
                    if (length !in 1..(15 * 1024 * 1024)) return send(out, 400, "application/json", "{\"ok\":false}".toByteArray(), false)
                    val body = ByteArray(length)
                    var n = 0
                    while (n < length) { val r = input.read(body, n, length - n); if (r < 0) break; n += r }
                    return faceSearch(out, body)
                }
                route(out, path, query, head)
            } catch (_: Exception) {}
        }
    }

    /** แขกส่งเซลฟี่มา → คืนรายการรูปที่มีหน้าคนนี้ (ไม่บันทึกเซลฟี่) */
    private fun faceSearch(out: OutputStream, body: ByteArray) {
        val res = org.json.JSONObject()
        if (!FaceIndex.enabled(app)) {
            res.put("ok", false).put("error", "off")
        } else {
            val bmp = android.graphics.BitmapFactory.decodeByteArray(body, 0, body.size, android.graphics.BitmapFactory.Options().apply {
                inSampleSize = 1
            })
            if (bmp == null) res.put("ok", false).put("error", "image")
            else {
                val ids = runCatching { FaceIndex.search(bmp) }.getOrNull()
                bmp.recycle()
                if (ids == null) res.put("ok", false).put("error", "noface")
                else res.put("ok", true).put("ids", org.json.JSONArray(ids)).put("pending", FaceIndex.pendingCount)
            }
        }
        send(out, 200, "application/json", res.toString().toByteArray(), false)
    }

    /** รายการรูปจาก ids=a,b,c (เฉพาะรูปที่มีอยู่จริง) */
    private fun pick(q: Map<String, String>) =
        (q["ids"] ?: "").split(',').filter { it.isNotBlank() }.distinct().take(300).mapNotNull { PhotoStore.byId(app, it) }

    private fun route(out: OutputStream, path: String, q: Map<String, String>, head: Boolean) {
        val seg = path.trim('/').split('/')
        val entry = { seg.getOrNull(1)?.let { PhotoStore.byId(app, it) } }
        when (seg[0]) {
            "" -> html(out, WebPages.gallery(), head)
            "api" -> {
                val arr = org.json.JSONArray()
                PhotoStore.all(app).forEach { arr.put(org.json.JSONObject().put("id", it.id).put("t", it.time)) }
                send(out, 200, "application/json", arr.toString().toByteArray(), head)
            }
            "p" -> entry()?.let { html(out, WebPages.selection(listOf(it.id)), head) } ?: notFound(out)
            "s" -> pick(q).let { if (it.isEmpty()) notFound(out) else html(out, WebPages.selection(it.map { e -> e.id }), head) }
            "img" -> entry()?.let { file(out, it.file, null, head) } ?: notFound(out)
            "t" -> entry()?.let { file(out, if (it.thumb.exists()) it.thumb else it.file, null, head) } ?: notFound(out)
            "dl" -> entry()?.let { file(out, it.file, it.file.name, head) } ?: notFound(out)
            "zip" -> pick(q).let { if (it.isEmpty()) notFound(out) else zip(out, it, head) }
            "qr" -> {
                val t = (q["t"] ?: "").take(1500)
                if (t.isBlank()) return notFound(out)
                val bos = java.io.ByteArrayOutputStream()
                Qr.make(t, 600).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bos)
                send(out, 200, "image/png", bos.toByteArray(), head)
            }
            "ping" -> send(out, 200, "application/json", """{"ok":true,"app":"PhotoBoothPhone"}""".toByteArray(), head)
            else -> notFound(out)
        }
    }

    /** ดาวน์โหลดหลายรูปเป็นไฟล์ ZIP (ส่งทีละไฟล์ ไม่ต้องสร้างไฟล์ชั่วคราว) */
    private fun zip(out: OutputStream, list: List<PhotoStore.Entry>, head: Boolean) {
        val name = "PhotoBooth_${list.size}.zip"
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\n" +
                "Content-Disposition: attachment; filename=\"$name\"\r\nConnection: close\r\n\r\n").toByteArray())
        if (head) { out.flush(); return }
        val z = java.util.zip.ZipOutputStream(out)
        z.setLevel(java.util.zip.Deflater.NO_COMPRESSION) // JPEG บีบอัดอยู่แล้ว ไม่ต้องบีบซ้ำ ส่งได้เร็ว
        for (e in list) {
            if (!e.file.exists()) continue
            z.putNextEntry(java.util.zip.ZipEntry(e.file.name).apply { time = e.time })
            e.file.inputStream().use { it.copyTo(z, 256 * 1024) }
            z.closeEntry()
        }
        z.finish()
        out.flush()
    }

    private fun html(out: OutputStream, body: String, head: Boolean) =
        send(out, 200, "text/html; charset=utf-8", body.toByteArray(Charsets.UTF_8), head)

    private fun notFound(out: OutputStream) =
        send(out, 404, "text/html; charset=utf-8", WebPages.message(App.s(R.string.web_not_found)).toByteArray(), false)

    private fun send(out: OutputStream, code: Int, type: String, body: ByteArray, head: Boolean) {
        val status = when (code) { 200 -> "200 OK"; 400 -> "400 Bad Request"; else -> "404 Not Found" }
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
    private fun t(id: Int, vararg a: Any) = esc(App.s(id, *a))

    private const val CSS = """
body{margin:0;background:#101114;color:#f2f2f2;font-family:'Noto Sans Lao','Phetsarath OT',system-ui,sans-serif;-webkit-tap-highlight-color:transparent}
header{padding:14px 16px;font-size:19px;font-weight:700;position:sticky;top:0;background:#101114ee;z-index:2}
header small{display:block;font-size:13px;font-weight:400;color:#9aa0a6;margin-top:2px}
main{padding:0 8px 120px;max-width:1300px;margin:auto}
.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(110px,1fr));gap:6px}
@media(min-width:700px){.grid{grid-template-columns:repeat(auto-fill,minmax(170px,1fr))}}
.it{position:relative;aspect-ratio:1;border-radius:12px;overflow:hidden;background:#222;cursor:pointer}
.it img{width:100%;height:100%;object-fit:cover;display:block}
.it .ck{position:absolute;top:6px;left:6px;width:28px;height:28px;border-radius:50%;border:2px solid #fff;background:#0006;
display:flex;align-items:center;justify-content:center;font-weight:700}
.it.on{outline:4px solid #3ddc84;outline-offset:-4px}.it.on .ck{background:#3ddc84;border-color:#3ddc84;color:#06210f}
.it .zm{position:absolute;bottom:6px;right:6px;background:#000a;color:#fff;border-radius:10px;padding:4px 8px;font-size:15px;text-decoration:none}
.bar{position:fixed;left:0;right:0;bottom:0;background:#1c1d22;padding:10px 12px calc(10px + env(safe-area-inset-bottom));display:flex;gap:8px;align-items:center;z-index:3;box-shadow:0 -4px 16px #0008}
.bar .n{flex:1;font-size:15px}
.b{border:0;border-radius:14px;padding:14px 16px;font-size:16px;font-weight:700;background:#2a2c33;color:#f2f2f2;text-decoration:none;text-align:center;cursor:pointer;font-family:inherit}
.b.go{background:#3ddc84;color:#06210f}.b:disabled{opacity:.4}
.one{display:flex;flex-direction:column;align-items:center;gap:10px;margin:8px 0 22px}
.one img{max-width:100%;max-height:78vh;border-radius:12px}
.one .b{width:100%;max-width:420px;box-sizing:border-box}
.hint{color:#9aa0a6;font-size:14px;text-align:center;margin:8px}
.ov{position:fixed;inset:0;background:#000d;display:none;align-items:center;justify-content:center;z-index:9;flex-direction:column;gap:14px;padding:20px}
.ov img{width:min(80vw,420px);background:#fff;border-radius:16px;padding:12px}
.fs{display:flex;flex-wrap:wrap;gap:8px;align-items:center;margin-top:10px}.fs small{flex-basis:100%}
.fs .b{padding:10px 14px;font-size:15px}.fm{font-size:14px;font-weight:400;color:#f2f2f2}
"""

    private fun page(title: String, body: String) = """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover"><title>${esc(title)}</title><style>$CSS</style></head><body>$body</body></html>"""

    /** หน้ารวมรูป: แตะเลือกหลายรูป → ดาวน์โหลด / QR ของรูปที่เลือก */
    fun gallery(): String {
        val L = org.json.JSONObject()
            .put("sel", App.s(R.string.web_selected)).put("none", App.s(R.string.web_empty))
            .put("count", App.s(R.string.web_count, 0))
            .put("fwait", App.s(R.string.web_face_wait)).put("ffound", App.s(R.string.web_face_found))
            .put("fnone", App.s(R.string.web_face_none)).put("fnoface", App.s(R.string.web_face_noface))
        val face = if (!FaceIndex.enabled(App.ctx)) "" else """<div class="fs"><label class="b go" for="sf">${t(R.string.web_face_btn)}</label>
<input type="file" id="sf" accept="image/*" capture="user" style="display:none">
<span id="fmsg" class="fm"></span><button class="b" id="fclr" style="display:none">${t(R.string.web_face_clear)}</button>
<small>${t(R.string.web_face_privacy)}</small></div>"""
        return page(App.s(R.string.web_title), """
<header>📷 ${t(R.string.web_title)} <span id="cnt"></span><small>${t(R.string.web_tap_hint)}</small>
$face</header>
<main><div class="grid" id="g"></div><p class="hint" id="empty" style="display:none">${t(R.string.web_empty)}</p></main>
<div class="bar"><span class="n" id="n"></span>
<button class="b" id="all">${t(R.string.web_select_all)}</button>
<button class="b" id="qr" disabled>▦ QR</button>
<button class="b go" id="dl" disabled>${t(R.string.web_download_sel)}</button></div>
<div class="ov" id="ov"><img id="qi" alt=""><div class="hint" style="color:#fff">${t(R.string.web_qr_hint)}</div>
<button class="b" onclick="ov.style.display='none'">✕</button></div>
<script>
const L=$L;let ids=[],sel=new Set();
const g=document.getElementById('g'),n=document.getElementById('n'),dl=document.getElementById('dl'),qr=document.getElementById('qr'),ov=document.getElementById('ov');
function selUrl(){return location.origin+'/s?ids='+[...sel].join(',')}
function upd(){n.textContent=L.sel.replace('%d',sel.size);dl.disabled=qr.disabled=sel.size==0;
 document.getElementById('cnt').textContent='· '+ids.length}
function card(id){const d=document.createElement('div');d.className='it'+(sel.has(id)?' on':'');d.dataset.id=id;
 d.innerHTML='<img loading="lazy" src="/t/'+encodeURIComponent(id)+'"><span class="ck">✓</span><a class="zm" href="/p/'+encodeURIComponent(id)+'">🔍</a>';
 d.onclick=e=>{if(e.target.classList.contains('zm'))return;sel.has(id)?sel.delete(id):sel.add(id);d.classList.toggle('on');upd()};return d}
async function load(){try{const r=await fetch('/api',{cache:'no-store'});const list=(await r.json()).map(x=>x.id);
 if(list.join()==ids.join())return;const old=new Set(ids);ids=list;
 if(old.size==0){g.innerHTML='';ids.forEach(i=>g.appendChild(card(i)))}
 else{ids.filter(i=>!old.has(i)).reverse().forEach(i=>g.prepend(card(i)))}
 if(typeof applyFilter=='function')applyFilter();
 document.getElementById('empty').style.display=ids.length?'none':'block';upd()}catch(e){}}
document.getElementById('all').onclick=()=>{const on=sel.size<ids.length;sel=new Set(on?ids:[]);
 document.querySelectorAll('.it').forEach(d=>d.classList.toggle('on',on));upd()};
dl.onclick=()=>{if(sel.size==1)location.href='/dl/'+encodeURIComponent([...sel][0]);else location.href=selUrl()};
qr.onclick=()=>{document.getElementById('qi').src='/qr?t='+encodeURIComponent(selUrl());ov.style.display='flex'};
let only=null;
function applyFilter(){document.querySelectorAll('.it').forEach(d=>d.style.display=(!only||only.has(d.dataset.id))?'':'none')}
const sf=document.getElementById('sf');
if(sf){const fm=document.getElementById('fmsg'),fc=document.getElementById('fclr');
 fc.onclick=()=>{only=null;applyFilter();fm.textContent='';fc.style.display='none'};
 sf.onchange=async()=>{const f=sf.files[0];if(!f)return;fm.textContent=L.fwait;
  try{const img=await createImageBitmap(f,{imageOrientation:'from-image'}).catch(()=>createImageBitmap(f));
   const s=Math.min(1,1024/Math.max(img.width,img.height));const c=document.createElement('canvas');
   c.width=Math.round(img.width*s);c.height=Math.round(img.height*s);c.getContext('2d').drawImage(img,0,0,c.width,c.height);
   const blob=await new Promise(r=>c.toBlob(r,'image/jpeg',0.9));
   const r=await fetch('/face',{method:'POST',body:blob});const j=await r.json();
   if(!j.ok){fm.textContent=j.error=='noface'?L.fnoface:L.fnone;return}
   only=new Set(j.ids);applyFilter();fc.style.display='';
   fm.textContent=j.ids.length?L.ffound.replace('%d',j.ids.length):L.fnone;
   sel=new Set(j.ids);document.querySelectorAll('.it').forEach(d=>d.classList.toggle('on',sel.has(d.dataset.id)));upd();
  }catch(e){fm.textContent=L.fnone}finally{sf.value=''}}}
load();setInterval(load,8000);
</script>""")
    }

    /** หน้ารูปที่เลือก: แสดงทุกรูปพร้อมปุ่มดาวน์โหลดทีละรูป + ดาวน์โหลดทั้งหมด (ZIP) */
    fun selection(ids: List<String>): String {
        val q = ids.joinToString(",") { java.net.URLEncoder.encode(it, "UTF-8") }
        // ดาวน์โหลดทีละไฟล์ต่อกัน (ไม่ใช่ ZIP) รูปเข้าเครื่องได้เลย ไม่ต้องแตกไฟล์
        val zipBtn = if (ids.size > 1) """<div class="one"><button class="b go" id="dla">${t(R.string.web_download_all, ids.size)}</button></div>
<script>document.getElementById('dla').onclick=function(){var a=[...document.querySelectorAll('a[download]')],i=0;
(function next(){if(i>=a.length)return;a[i++].click();setTimeout(next,900)})()}</script>""" else ""
        val items = ids.joinToString("") {
            val i = esc(java.net.URLEncoder.encode(it, "UTF-8"))
            """<div class="one"><img src="/img/$i" alt=""><a class="b go" href="/dl/$i" download>${t(R.string.web_download)}</a></div>"""
        }
        return page(App.s(R.string.web_title), """<header>📷 ${t(R.string.web_title)} · ${t(R.string.web_count, ids.size)}
<small>${t(R.string.web_save_hint)}</small></header><main>$zipBtn$items
<div class="one"><a class="b" href="/">${t(R.string.web_all)}</a></div></main>""")
    }

    fun message(text: String) = page(text, """<header>${esc(text)}</header><main><a class="b" href="/">←</a></main>""")
}
