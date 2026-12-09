package com.boss.photobooth

import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.RandomAccessFile

/**
 * ดึงรูป JPEG ที่ฝังอยู่ในไฟล์ RAW ของ Sony (.ARW)
 * กล้องรุ่นใหม่ (A7 IV, A7V, A1 ฯลฯ) ฝัง JPEG ขนาดเต็มไว้ในไฟล์ RAW
 * จึงใช้ได้แม้กล้องตั้งถ่ายเป็น RAW อย่างเดียว
 */
object RawJpeg {

    fun isRaw(f: File) = f.extension.lowercase() in setOf("arw", "srf", "sr2")

    /** คืนไฟล์ .JPG ที่ดึงออกมา หรือ null ถ้าไม่มี JPEG ฝังอยู่ */
    fun extract(raw: File, out: File): File? {
        val best = RandomAccessFile(raw, "r").use { findLargest(it) } ?: return null
        RandomAccessFile(raw, "r").use { r ->
            r.seek(best.first)
            val buf = ByteArray(best.second.toInt())
            r.readFully(buf)
            if (buf.size < 4 || buf[0] != 0xFF.toByte() || buf[1] != 0xD8.toByte()) return null
            out.writeBytes(buf)
        }
        // JPEG ที่ฝังไม่มี EXIF: คัดลอกการหมุนและเวลาถ่ายจาก RAW มาใส่
        try {
            val src = ExifInterface(raw.absolutePath)
            val dst = ExifInterface(out.absolutePath)
            listOf(ExifInterface.TAG_ORIENTATION, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME)
                .forEach { t -> src.getAttribute(t)?.let { dst.setAttribute(t, it) } }
            dst.saveAttributes()
        } catch (_: Exception) {}
        return out
    }

    /** หา JPEG ที่ใหญ่ที่สุด (offset, length) จากทุก IFD และ SubIFD */
    private fun findLargest(r: RandomAccessFile): Pair<Long, Long>? {
        val head = ByteArray(8)
        r.readFully(head)
        val le = head[0] == 'I'.code.toByte()
        fun u16(p: Long): Int { r.seek(p); val a = r.read(); val b = r.read(); return if (le) a or (b shl 8) else (a shl 8) or b }
        fun u32(p: Long): Long {
            r.seek(p); val b = ByteArray(4); r.readFully(b)
            val v = if (le) (b[0].toLong() and 0xff) or ((b[1].toLong() and 0xff) shl 8) or ((b[2].toLong() and 0xff) shl 16) or ((b[3].toLong() and 0xff) shl 24)
            else (b[3].toLong() and 0xff) or ((b[2].toLong() and 0xff) shl 8) or ((b[1].toLong() and 0xff) shl 16) or ((b[0].toLong() and 0xff) shl 24)
            return v
        }
        val len = r.length()
        var best: Pair<Long, Long>? = null
        val seen = HashSet<Long>()
        val queue = ArrayDeque<Long>().apply { add(u32(4)) }
        while (queue.isNotEmpty() && seen.size < 32) {
            val off = queue.removeFirst()
            if (off <= 0 || off + 2 >= len || !seen.add(off)) continue
            val n = u16(off)
            if (n <= 0 || n > 500) continue
            var jOff = -1L; var jLen = -1L
            for (i in 0 until n) {
                val p = off + 2 + i * 12
                val tag = u16(p); val type = u16(p + 2); val count = u32(p + 4)
                val value = if (type == 3 && count == 1L) u16(p + 8).toLong() else u32(p + 8)
                when (tag) {
                    0x201 -> jOff = value
                    0x202 -> jLen = value
                    0x14A -> if (count == 1L) queue.add(value) else for (k in 0 until minOf(count, 8L)) queue.add(u32(value + 4 * k))
                }
            }
            if (jOff > 0 && jLen > 0 && jOff + jLen <= len && (best == null || jLen > best.second)) best = jOff to jLen
            queue.add(u32(off + 2 + n * 12L))
        }
        return best
    }
}
