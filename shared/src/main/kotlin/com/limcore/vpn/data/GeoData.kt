package com.limcore.vpn.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/**
 * The country codes (tags) of a v2ray geoip.dat / geosite.dat: both are protobuf lists
 * (GeoIPList / GeoSiteList) of repeated entries in field 1, each entry a message whose field 1
 * is the code string and field 2 its repeated CIDR / Domain messages.
 */
object GeoData {

    /** The data isn't such a list (truncated, an HTML page, an empty file). */
    class InvalidGeoFile(message: String) : IOException(message)

    /** A protobuf reader over [data]: just what the two lists need, every read bounds-checked. */
    private class Reader(private val data: ByteArray, var pos: Int, private val end: Int) {
        val atEnd get() = pos >= end

        fun varint(): Long {
            var value = 0L
            var shift = 0
            while (shift < 64) {
                if (pos >= end) throw invalid()
                val byte = data[pos++].toInt() and 0xff
                value = value or ((byte and 0x7f).toLong() shl shift)
                if (byte and 0x80 == 0) return value
                shift += 7
            }
            throw invalid()
        }

        /** A length-delimited field: its start and size. */
        fun bytes(): Pair<Int, Int> {
            val length = varint()
            if (length < 0 || length > end - pos) throw invalid()
            val start = pos
            pos += length.toInt()
            return start to length.toInt()
        }

        fun skip(wireType: Int) {
            when (wireType) {
                0 -> varint()
                1 -> advance(8)
                2 -> bytes()
                5 -> advance(4)
                else -> throw invalid() // groups (3, 4) aren't used by these files
            }
        }

        private fun advance(n: Int) {
            if (end - pos < n) throw invalid()
            pos += n
        }
    }

    private fun invalid() = InvalidGeoFile("cannot parse invalid wire-format data")

    /** The codes in the order the file stores them; throws [InvalidGeoFile] if it isn't a geo list. */
    fun codes(data: ByteArray): List<String> {
        if (data.isEmpty()) throw InvalidGeoFile("empty file")
        val result = mutableListOf<String>()
        val list = Reader(data, 0, data.size)
        while (!list.atEnd) {
            val key = list.varint()
            val field = (key ushr 3).toInt()
            val wire = (key and 7).toInt()
            if (field != 1 || wire != 2) {
                list.skip(wire)
                continue
            }
            val (start, size) = list.bytes()
            val entry = Reader(data, start, start + size)
            var code = ""
            while (!entry.atEnd) {
                val entryKey = entry.varint()
                if ((entryKey ushr 3).toInt() == 1 && (entryKey and 7).toInt() == 2) {
                    val (textStart, length) = entry.bytes()
                    code = String(data, textStart, length, Charsets.UTF_8)
                } else {
                    entry.skip((entryKey and 7).toInt())
                }
            }
            if (code.isEmpty()) throw InvalidGeoFile("an entry without a code")
            result += code
        }
        if (result.isEmpty()) throw InvalidGeoFile("no entries")
        return result
    }

    fun readFile(file: File): List<String> = codes(file.readBytes())

    private class Cached(val size: Long, val modified: Long, val tags: Set<String>)

    private val cache = mutableMapOf<String, Cached>()

    /**
     * The tags of a file lower-cased, for dropping rules the file lacks; null if it can't be read.
     * Kept per path while its size and time stay the same (the files are a few megabytes).
     */
    fun tagSet(file: File): Set<String>? {
        if (!file.isFile) return null
        val size = file.length()
        val modified = file.lastModified()
        synchronized(cache) {
            cache[file.path]?.takeIf { it.size == size && it.modified == modified }?.let { return it.tags }
        }
        val tags = runCatching { readFile(file).map { it.lowercase() }.toSet() }.getOrNull()
        synchronized(cache) {
            if (tags == null) cache.remove(file.path) else cache[file.path] = Cached(size, modified, tags)
        }
        return tags
    }

    /** A tiny list with these codes (one entry each, an empty field 2): tests. */
    fun make(codes: List<String>): ByteArray {
        fun ByteArrayOutputStream.varint(value: Long) {
            var v = value
            do {
                var byte = (v and 0x7f).toInt()
                v = v ushr 7
                if (v != 0L) byte = byte or 0x80
                write(byte)
            } while (v != 0L)
        }
        val out = ByteArrayOutputStream()
        for (code in codes) {
            val text = code.toByteArray()
            val entry = ByteArrayOutputStream()
            entry.write(0x0a) // field 1, length-delimited: the code
            entry.varint(text.size.toLong())
            entry.write(text)
            entry.write(0x12) // field 2: one empty rule message
            entry.write(0x00)
            out.write(0x0a)
            out.varint(entry.size().toLong())
            out.write(entry.toByteArray())
        }
        return out.toByteArray()
    }
}
