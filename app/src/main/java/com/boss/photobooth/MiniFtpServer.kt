package com.boss.photobooth

import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.concurrent.thread

/**
 * เซิร์ฟเวอร์ FTP ขนาดเล็กสำหรับรับรูปจากกล้อง Sony (โหมด Passive)
 * ทุกไฟล์ที่ส่งเสร็จจะเรียก [onFileReceived]
 */
class MiniFtpServer(
    private val port: Int,
    private val user: String,
    private val password: String,
    private val root: File,
    private val onFileReceived: (File, Long) -> Unit,
) {
    @Volatile private var serverSocket: ServerSocket? = null
    private val sessions = CopyOnWriteArraySet<Session>()

    fun start() {
        root.mkdirs()
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.receiveBufferSize = 1024 * 1024
        ss.bind(InetSocketAddress(port))
        serverSocket = ss
        thread(name = "ftp-accept", isDaemon = true) {
            while (!ss.isClosed) {
                try {
                    val s = ss.accept()
                    val session = Session(s)
                    sessions.add(session)
                    thread(name = "ftp-session", isDaemon = true) { session.run() }
                } catch (e: IOException) {
                    if (!ss.isClosed) BoothLog.log(App.s(R.string.log_ftp_error, e.message ?: ""))
                }
            }
        }
    }

    fun stop() {
        closeQuietly(serverSocket)
        serverSocket = null
        sessions.forEach { it.close() }
        sessions.clear()
    }

    private fun closeQuietly(c: Closeable?) {
        try { c?.close() } catch (_: Exception) {}
    }

    private inner class Session(private val control: Socket) {
        private val reader = BufferedReader(InputStreamReader(control.getInputStream(), Charsets.UTF_8))
        private val out = control.getOutputStream()
        private var loggedIn = false
        private var pendingUser: String? = null
        private var cwd = "/"
        private var passive: ServerSocket? = null
        private var activeAddr: InetSocketAddress? = null
        private var renameFrom: File? = null
        private var restOffset = 0L

        fun close() {
            closeQuietly(passive)
            closeQuietly(control)
        }

        private fun reply(text: String) {
            android.util.Log.i("PhotoBoothFTP", "> $text")
            out.write((text + "\r\n").toByteArray(Charsets.UTF_8))
            out.flush()
        }

        fun run() {
            try {
                control.soTimeout = 30 * 60 * 1000
                reply("220 PhotoBooth FTP ready")
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    // บันทึกคำสั่งจากกล้องไว้ดูปัญหา (ซ่อนรหัสผ่าน)
                    android.util.Log.i("PhotoBoothFTP", "< " + if (line.startsWith("PASS", true)) "PASS ****" else line)
                    val sp = line.indexOf(' ')
                    val cmd = (if (sp < 0) line else line.substring(0, sp)).uppercase(Locale.US)
                    val arg = if (sp < 0) "" else line.substring(sp + 1).trimEnd()
                    if (!handle(cmd, arg)) break
                }
            } catch (_: Exception) {
            } finally {
                close()
                sessions.remove(this)
            }
        }

        private fun virtualPath(arg: String): String {
            val p = if (arg.startsWith("/")) arg else "$cwd/$arg"
            val parts = ArrayList<String>()
            for (seg in p.split('/')) {
                when (seg) {
                    "", "." -> {}
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                    else -> parts.add(seg)
                }
            }
            return "/" + parts.joinToString("/")
        }

        private fun toFile(vpath: String): File = if (vpath == "/") root else File(root, vpath.substring(1))

        private fun openData(): Socket {
            val ps = passive
            if (ps != null) {
                try {
                    return ps.accept()
                } finally {
                    closeQuietly(ps)
                    passive = null
                }
            }
            val a = activeAddr ?: throw IOException("No data connection")
            return Socket().apply { connect(a, 15000) }
        }

        private fun openPassive(): Int {
            closeQuietly(passive)
            activeAddr = null
            val ps = ServerSocket()
            ps.reuseAddress = true
            ps.receiveBufferSize = 1024 * 1024 // บัฟเฟอร์ใหญ่ รับรูปจากกล้องได้เร็วขึ้น
            ps.bind(InetSocketAddress(0))
            ps.soTimeout = 20000
            passive = ps
            return ps.localPort
        }

        /** คืนค่า false เมื่อต้องปิดการเชื่อมต่อ */
        private fun handle(cmd: String, arg: String): Boolean {
            val openCmds = setOf("USER", "PASS", "QUIT", "SYST", "FEAT", "OPTS", "NOOP", "AUTH")
            if (!loggedIn && cmd !in openCmds) {
                reply("530 Please login")
                return true
            }
            when (cmd) {
                "USER" -> { pendingUser = arg; reply("331 Password required") }
                "PASS" -> {
                    if (pendingUser == user && arg == password) {
                        loggedIn = true
                        val me = control.localAddress.hostAddress?.removePrefix("::ffff:") ?: ""
                        if (me.isNotEmpty()) Prefs.setCamIp(App.ctx, me)
                        BoothLog.log(App.s(R.string.log_camera_connected, control.inetAddress.hostAddress ?: ""))
                        reply("230 Logged in")
                    } else {
                        BoothLog.log(App.s(R.string.log_camera_bad_login))
                        BoothLog.alert(App.s(R.string.alert_bad_login, user))
                        reply("530 Login incorrect")
                    }
                }
                "AUTH" -> {
                    // กล้อง Sony รุ่นใหม่ (A7V, A1 II ฯลฯ) เปิด "Secure Protocol" ไว้เป็นค่าเริ่มต้น
                    BoothLog.log(App.s(R.string.alert_secure_on))
                    BoothLog.alert(App.s(R.string.alert_secure_on))
                    reply("502 TLS not supported, turn Secure Protocol off")
                }
                "SYST" -> reply("215 UNIX Type: L8")
                "FEAT" -> reply("211-Features:\r\n UTF8\r\n PASV\r\n EPSV\r\n SIZE\r\n MDTM\r\n REST STREAM\r\n211 End")
                "OPTS" -> reply("200 OK")
                "NOOP" -> reply("200 OK")
                "TYPE", "MODE", "STRU", "ALLO" -> reply("200 OK")
                "SITE" -> reply("202 Not implemented")
                "PWD", "XPWD" -> reply("257 \"$cwd\" is current directory")
                "CWD", "XCWD" -> {
                    val vp = virtualPath(arg)
                    val f = toFile(vp)
                    if (!f.exists()) f.mkdirs()
                    if (f.isDirectory) { cwd = vp; reply("250 OK") } else reply("550 Not a directory")
                }
                "CDUP", "XCUP" -> { cwd = virtualPath(".."); reply("250 OK") }
                "MKD", "XMKD" -> {
                    val vp = virtualPath(arg)
                    toFile(vp).mkdirs()
                    reply("257 \"$vp\" created")
                }
                "RMD", "XRMD" -> if (toFile(virtualPath(arg)).delete()) reply("250 OK") else reply("550 Failed")
                "DELE" -> if (toFile(virtualPath(arg)).delete()) reply("250 OK") else reply("550 Failed")
                "RNFR" -> {
                    val f = toFile(virtualPath(arg))
                    if (f.exists()) { renameFrom = f; reply("350 Ready") } else reply("550 Not found")
                }
                "RNTO" -> {
                    val from = renameFrom
                    renameFrom = null
                    if (from != null && from.renameTo(toFile(virtualPath(arg)))) reply("250 OK") else reply("550 Failed")
                }
                "SIZE" -> {
                    val f = toFile(virtualPath(arg))
                    if (f.isFile) reply("213 ${f.length()}") else reply("550 Not found")
                }
                "MDTM" -> {
                    val f = toFile(virtualPath(arg))
                    if (f.exists()) {
                        val df = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                        reply("213 ${df.format(Date(f.lastModified()))}")
                    } else reply("550 Not found")
                }
                "REST" -> {
                    restOffset = arg.toLongOrNull() ?: 0L
                    reply("350 Restarting at $restOffset")
                }
                "PASV" -> {
                    val raw = control.localAddress.address
                    // รองรับทั้ง IPv4 ปกติ และ IPv4 ที่ห่อใน IPv6 (::ffff:a.b.c.d)
                    val v4 = when {
                        raw.size == 4 -> raw
                        raw.size == 16 && raw[10] == 0xff.toByte() && raw[11] == 0xff.toByte() -> raw.copyOfRange(12, 16)
                        else -> null
                    }
                    if (v4 == null) { reply("425 Use EPSV"); return true }
                    val p = openPassive()
                    val h = v4.joinToString(",") { (it.toInt() and 0xff).toString() }
                    reply("227 Entering Passive Mode ($h,${p shr 8},${p and 0xff})")
                }
                "EPSV" -> {
                    val p = openPassive()
                    reply("229 Entering Extended Passive Mode (|||$p|)")
                }
                "PORT" -> {
                    val n = arg.split(',').mapNotNull { it.trim().toIntOrNull() }
                    if (n.size != 6) { reply("501 Bad PORT"); return true }
                    closeQuietly(passive); passive = null
                    val addr = InetAddress.getByName("${n[0]}.${n[1]}.${n[2]}.${n[3]}")
                    activeAddr = InetSocketAddress(addr, n[4] * 256 + n[5])
                    reply("200 PORT OK")
                }
                "STOR", "APPE" -> store(arg, cmd == "APPE")
                "LIST", "NLST" -> list(arg, cmd == "NLST")
                "ABOR" -> reply("226 Aborted")
                "QUIT" -> { reply("221 Bye"); return false }
                else -> {
                    BoothLog.log(App.s(R.string.log_ftp_unsupported, cmd))
                    reply("502 Command not implemented")
                }
            }
            return true
        }

        private fun store(arg: String, append: Boolean) {
            val target = toFile(virtualPath(arg))
            target.parentFile?.mkdirs()
            val offset = restOffset
            restOffset = 0
            reply("150 Ready to receive")
            val t0 = System.currentTimeMillis()
            try {
                openData().use { ds ->
                    ds.soTimeout = 60000
                    ds.receiveBufferSize = 1024 * 1024
                    if (append || offset > 0) {
                        if (offset > 0) RandomAccessFile(target, "rw").use { it.setLength(offset) }
                        FileOutputStream(target, true).use { fos -> ds.getInputStream().copyTo(fos, 256 * 1024) }
                    } else {
                        val tmp = File(target.parentFile, ".part_" + target.name)
                        FileOutputStream(tmp).use { fos -> ds.getInputStream().copyTo(fos, 256 * 1024) }
                        target.delete()
                        if (!tmp.renameTo(target)) throw IOException("rename failed")
                    }
                }
                reply("226 Transfer complete")
                onFileReceived(target, System.currentTimeMillis() - t0)
            } catch (e: IOException) {
                BoothLog.log(App.s(R.string.log_receive_failed, e.message ?: ""))
                reply("426 Transfer failed")
            }
        }

        private fun list(arg: String, namesOnly: Boolean) {
            val pathArg = arg.split(' ').filterNot { it.startsWith("-") }.joinToString(" ")
            val dir = toFile(virtualPath(pathArg))
            val files = when {
                dir.isDirectory -> dir.listFiles()?.filterNot { it.name.startsWith(".part_") }.orEmpty()
                dir.exists() -> listOf(dir)
                else -> emptyList()
            }
            reply("150 Here comes the listing")
            try {
                openData().use { ds ->
                    val df = SimpleDateFormat("MMM dd HH:mm", Locale.US)
                    val sb = StringBuilder()
                    for (f in files) {
                        if (namesOnly) sb.append(f.name)
                        else sb.append(
                            String.format(
                                Locale.US, "%s 1 owner group %13d %s %s",
                                if (f.isDirectory) "drwxr-xr-x" else "-rw-r--r--",
                                f.length(), df.format(Date(f.lastModified())), f.name
                            )
                        )
                        sb.append("\r\n")
                    }
                    ds.getOutputStream().apply { write(sb.toString().toByteArray(Charsets.UTF_8)); flush() }
                }
                reply("226 Listing done")
            } catch (e: IOException) {
                reply("425 Cannot open data connection")
            }
        }
    }
}
