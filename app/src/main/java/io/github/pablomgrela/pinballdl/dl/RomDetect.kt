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

    // Anywhere in a statement: "cGameName = ...", "Dim cGameName : cGameName = ...",
    // "Case 1: cGameName = ...", "Controller.GameName = ...", ".GameName = ..." (With Controller).
    private val ASSIGN = Regex(
        """(?<![A-Za-z0-9_])c?GameName[ \t]*=[ \t]*"([A-Za-z0-9_\-]{2,32})"""",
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
            val code = stripComment(line)
            for (m in ASSIGN.findAll(code)) {
                val name = m.groupValues[1]
                if (rom.isEmpty()) rom = name else if (name != rom && name !in alts) alts.add(name)
            }
            // Commented-out alternatives: ' cGameName = "mm_109b"
            for (m in ASSIGN.findAll(line.substring(code.length))) {
                val name = m.groupValues[1]
                if (name !in alts) alts.add(name)
            }
        }
        return Info(true, rom, alts.filter { it != rom })
    }

    /**
     * First of [candidates] that appears as a quoted string ("mm_109c") in the table file, in file
     * order. Used when the ROM is chosen in a way we can't read (variables, RomSet menus...).
     */
    fun findQuoted(vpx: File, candidates: List<String>): String? {
        if (candidates.isEmpty()) return null
        val needles = candidates.map { "\"" + it.lowercase() + "\"" }
        var best: Pair<Long, String>? = null
        RandomAccessFile(vpx, "r").use { raf ->
            val len = raf.length()
            val buf = ByteArray(CHUNK)
            var start = 0L
            while (start < len) {
                raf.seek(start)
                val n = raf.read(buf, 0, minOf(CHUNK.toLong(), len - start).toInt())
                if (n <= 0) break
                val low = String(buf, 0, n, Charsets.ISO_8859_1).lowercase()
                for ((i, nd) in needles.withIndex()) {
                    val pos = low.indexOf(nd)
                    if (pos >= 0 && (best == null || start + pos < best!!.first)) best = (start + pos) to candidates[i]
                }
                if (best != null || start + n >= len) break
                start += (n - 64).coerceAtLeast(1)
            }
        }
        return best?.second
    }
}
