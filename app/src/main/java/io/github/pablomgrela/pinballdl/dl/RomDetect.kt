package io.github.pablomgrela.pinballdl.dl

import java.io.File
import java.io.RandomAccessFile

/**
 * Which PinMAME ROM a .vpx needs, read from its script (stored as plain text inside the .vpx).
 * Tables driven by PinMAME call LoadVPM (or create VPinMAME.Controller); the ROM is the active
 * cGameName = "xxx" / Controller.GameName = "xxx" line. Originals often define cGameName for
 * high scores but never call LoadVPM, so they need no ROM. Port of pinball_rom.py.
 */
object RomDetect {
    data class Info(val usesPinmame: Boolean, val rom: String = "", val alternatives: List<String> = emptyList())

    private val ACTIVE = Regex(
        """^[ \t]*(?:(?:Const|Dim|Private|Public)[ \t]+)?(?:cGameName|(?:Controller)?\.GameName)[ \t]*=[ \t]*"([A-Za-z0-9_\-]{2,32})"""",
        RegexOption.IGNORE_CASE,
    )
    private val COMMENTED = Regex(
        """^[ \t]*'[ \t]*(?:Const[ \t]+)?cGameName[ \t]*=[ \t]*"([A-Za-z0-9_\-]{2,32})"""",
        RegexOption.IGNORE_CASE,
    )
    private val PIN_NEEDLES = listOf("loadvpm", "vpinmame.controller")
    private const val NAME_NEEDLE = "gamename"
    private const val CHUNK = 4 * 1024 * 1024
    private const val OVERLAP = 800
    private const val SPAN = 300
    private const val MAX_HITS = 400

    /** Drop a VBScript ' comment (ignoring apostrophes inside "strings"). */
    private fun stripComment(line: String): String {
        var inStr = false
        for ((i, ch) in line.withIndex()) {
            if (ch == '"') inStr = !inStr else if (ch == '\'' && !inStr) return line.substring(0, i)
        }
        return line
    }

    private fun lineAt(s: String, pos: Int): Pair<Int, String> {
        val lo = maxOf(0, pos - SPAN)
        val nl = s.lastIndexOf('\n', pos)
        val a = if (nl >= lo) nl + 1 else lo
        var b = s.indexOf('\n', pos)
        if (b == -1 || b > pos + SPAN) b = minOf(s.length, pos + SPAN)
        return a to s.substring(a, b).trimEnd('\r')
    }

    fun analyze(vpx: File): Info {
        val pinLines = sortedMapOf<Long, String>()
        val nameLines = sortedMapOf<Long, String>()
        RandomAccessFile(vpx, "r").use { raf ->
            val len = raf.length()
            val buf = ByteArray(CHUNK)
            var start = 0L
            while (start < len) {
                raf.seek(start)
                val n = raf.read(buf, 0, minOf(CHUNK.toLong(), len - start).toInt())
                if (n <= 0) break
                val s = String(buf, 0, n, Charsets.ISO_8859_1)
                val low = s.lowercase()
                val first = start == 0L
                val last = start + n >= len
                fun scan(needle: String, into: MutableMap<Long, String>) {
                    var pos = low.indexOf(needle)
                    while (pos != -1 && into.size < MAX_HITS) {
                        // Hits near a chunk edge are handled by the neighbouring chunk.
                        if ((first || pos >= SPAN + 50) && (last || pos < n - SPAN - 50)) {
                            val (a, line) = lineAt(s, pos)
                            into[start + a] = line
                        }
                        pos = low.indexOf(needle, pos + needle.length)
                    }
                }
                PIN_NEEDLES.forEach { scan(it, pinLines) }
                scan(NAME_NEEDLE, nameLines)
                if (last) break
                start += (n - OVERLAP).coerceAtLeast(1)
            }
        }
        val uses = pinLines.values.any { line ->
            val code = stripComment(line).lowercase()
            "loadvpm" in code || "vpinmame.controller" in code
        }
        if (!uses) return Info(false)
        var rom = ""
        val alts = mutableListOf<String>()
        for (line in nameLines.values) {
            val m = ACTIVE.find(line)
            if (m != null && rom.isEmpty()) {
                rom = m.groupValues[1]
                continue
            }
            COMMENTED.find(line)?.let { if (it.groupValues[1] !in alts) alts.add(it.groupValues[1]) }
        }
        return Info(true, rom, alts.filter { it != rom })
    }
}
