package com.andygev35.neo2kosync

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

object Hashing {
    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    fun md5Hex(s: String): String =
        hex(MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8)))

    /**
     * KOReader's default "binary" document hash (util.partialMD5).
     * Samples 1024 bytes at offsets 0, 1024, 4096, 16384, ... (1024 << 2i for i = 0..10).
     * The i = -1 step in KOReader's loop shifts by a negative count, which wraps to offset 0
     * in LuaJIT's bit library, so the first sample is the start of the file.
     * tools/partial_md5.py is a reference implementation of the same algorithm.
     */
    fun partialMd5(file: File): String {
        val md = MessageDigest.getInstance("MD5")
        val buf = ByteArray(1024)
        RandomAccessFile(file, "r").use { raf ->
            val len = raf.length()
            for (i in -1..10) {
                val offset = if (i < 0) 0L else 1024L shl (2 * i)
                if (offset >= len) break
                raf.seek(offset)
                var total = 0
                while (total < buf.size) {
                    val n = raf.read(buf, total, buf.size - total)
                    if (n < 0) break
                    total += n
                }
                if (total == 0) break
                md.update(buf, 0, total)
            }
        }
        return hex(md.digest())
    }
}
