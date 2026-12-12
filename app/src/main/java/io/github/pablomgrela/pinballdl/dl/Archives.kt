package io.github.pablomgrela.pinballdl.dl

import com.github.junrar.Junrar
import io.github.pablomgrela.pinballdl.net.Reporter
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

/** What a downloaded file is. Port of pinball_importer.inspect_candidate (+ B2S archives). */
enum class Kind { VPX, B2S, TABLE_ARCHIVE, ROM_ZIP, B2S_ARCHIVE, OTHER }

object Archives {
    private val ARCHIVE_EXTS = setOf("zip", "7z", "rar")
    private val ROM_EXT_RE = Regex(
        """^(\.(rom|bin|cpu|snd|vid|prg|chr|ic\d+|u\d+[a-z]?|l\d+[a-z]?|p\d+[a-z]?|s\d+[a-z]?|c\d+[a-z]?|d\d+[a-z]?|a\d+[a-z]?|g\d+[a-z]?|\d+[a-z]?))$""",
        RegexOption.IGNORE_CASE,
    )
    private val NOT_ROM_EXTS = setOf(".vpx", ".exe", ".dll", ".pdf", ".mp4", ".png", ".jpg", ".html", ".py", ".sh")

    fun isArchive(f: File) = f.extension.lowercase() in ARCHIVE_EXTS

    fun list(f: File): List<String> = runCatching {
        when (f.extension.lowercase()) {
            "zip" -> ZipFile(f).use { z -> z.entries().toList().filter { !it.isDirectory }.map { it.name } }
            "7z" -> SevenZFile.builder().setFile(f).get().use { z -> z.entries.filter { !it.isDirectory }.map { it.name } }
            "rar" -> Junrar.getContentsDescription(f).map { it.path.replace('\\', '/') }
            else -> emptyList()
        }
    }.getOrDefault(emptyList())

    private fun safeTarget(dest: File, name: String): File {
        val t = File(dest, name.replace('\\', '/'))
        val base = dest.canonicalPath + File.separator
        if (!t.canonicalPath.startsWith(base)) throw SecurityException("Ruta insegura en el archivo: $name")
        return t
    }

    private fun copyTo(input: InputStream, out: File, rep: Reporter) {
        out.parentFile?.mkdirs()
        out.outputStream().use { os ->
            val buf = ByteArray(262144)
            while (true) {
                rep.check()
                val n = input.read(buf)
                if (n < 0) break
                os.write(buf, 0, n)
            }
        }
    }

    fun extract(f: File, dest: File, rep: Reporter) {
        dest.mkdirs()
        rep.log("Descomprimiendo ${f.name}...")
        when (f.extension.lowercase()) {
            "zip" -> ZipFile(f).use { z ->
                for (e in z.entries()) {
                    if (e.isDirectory) continue
                    val out = safeTarget(dest, e.name)
                    z.getInputStream(e).use { copyTo(it, out, rep) }
                }
            }
            "7z" -> SevenZFile.builder().setFile(f).get().use { z ->
                var e = z.nextEntry
                while (e != null) {
                    if (!e.isDirectory && e.hasStream()) {
                        val out = safeTarget(dest, e.name)
                        copyTo(z.getInputStream(e), out, rep)
                    }
                    e = z.nextEntry
                }
            }
            "rar" -> try {
                Junrar.extract(f, dest)
            } catch (e: Exception) {
                throw IllegalStateException(
                    "No se pudo descomprimir ${f.name} (RAR5 no está soportado en Android): ${e.message}"
                )
            }
            else -> throw IllegalArgumentException("Formato no soportado: ${f.name}")
        }
    }

    private fun looksLikeRomZip(f: File, members: List<String>): Boolean {
        if (f.extension.lowercase() != "zip") return false
        val size = f.length()
        if (size == 0L || size > 64L * 1024 * 1024) return false
        if (members.isEmpty() || members.size > 40) return false
        val stem = f.nameWithoutExtension
        if (" " in stem || stem.length > 20) return false
        var romLike = 0
        for (m in members) {
            if ('/' in m.trim('/')) return false // ROM zips are flat
            val ext = if ('.' in m) "." + m.substringAfterLast('.') else ""
            if (ext.lowercase() in NOT_ROM_EXTS) return false
            if (ext.isEmpty() || ROM_EXT_RE.matches(ext)) romLike++
        }
        return romLike >= 1 && romLike.toDouble() / members.size >= 0.5
    }

    fun classify(f: File): Kind {
        if (!f.isFile || f.length() == 0L) return Kind.OTHER
        val ext = f.extension.lowercase()
        if (ext == "vpx") return Kind.VPX
        if (ext == "directb2s") return Kind.B2S
        if (ext !in ARCHIVE_EXTS) return Kind.OTHER
        val members = list(f).filter { "__macosx" !in it.lowercase() }
        if (members.isEmpty()) return Kind.OTHER
        if (members.any { it.lowercase().endsWith(".vpx") }) return Kind.TABLE_ARCHIVE
        if (looksLikeRomZip(f, members)) return Kind.ROM_ZIP
        if (members.any { it.lowercase().endsWith(".directb2s") }) return Kind.B2S_ARCHIVE
        return Kind.OTHER
    }

    /** Move src's contents into dst (merging), skipping macOS junk. */
    fun moveMerge(src: File, dst: File) {
        dst.mkdirs()
        for (item in src.listFiles().orEmpty()) {
            if (item.name == "__MACOSX" || item.name.startsWith("._")) continue
            val target = File(dst, item.name)
            if (item.isDirectory) {
                moveMerge(item, target)
            } else {
                if (target.exists()) target.delete()
                if (!item.renameTo(target)) {
                    item.copyTo(target, overwrite = true)
                    item.delete()
                }
            }
        }
    }

    /** Strip single wrapper folders ("Table/Table/...") so the table sits at the top. */
    fun contentRoot(dir: File): File {
        var root = dir
        while (true) {
            val kids = root.listFiles().orEmpty().filter { it.name != "__MACOSX" && !it.name.startsWith("._") }
            if (kids.size == 1 && kids[0].isDirectory) root = kids[0] else return root
        }
    }
}
