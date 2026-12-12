package io.github.pablomgrela.pinballdl.dl

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import io.github.pablomgrela.pinballdl.catalog.Catalog
import io.github.pablomgrela.pinballdl.catalog.CatalogLink
import io.github.pablomgrela.pinballdl.catalog.CatalogRelease
import io.github.pablomgrela.pinballdl.catalog.CatalogRepo
import io.github.pablomgrela.pinballdl.net.Reporter
import io.github.pablomgrela.pinballdl.net.Sites
import java.io.File

data class OutFile(val uri: String, val relPath: String, val size: Long)

data class InstallResult(val files: List<OutFile>, val warnings: List<String>, val summary: String)

/**
 * Downloads a table + the exact ROM its script asks for + its backglass, lays them out like a
 * VPinballX table folder and saves it in Download/Pinball/<Table>/:
 *
 *   <Table>.vpx, <Table>.directb2s, pinmame/roms/<rom>.zip, pinmame/altcolor/<rom>/...
 */
object Installer {
    const val ROOT = "Pinball"
    private val ALTCOLOR_EXTS = setOf("pal", "vni", "crz", "cromc")

    fun sanitizeFolder(name: String): String =
        name.replace(Regex("""[<>:"/\\|?*\x00-\x1f]"""), " ").replace(Regex("\\s+"), " ").trim(' ', '.', '_', '-')
            .ifEmpty { "Pinball Table" }

    private fun fetch(link: CatalogLink, dest: File, rep: Reporter, label: String): List<File> {
        val prog: (Long, Long) -> Unit = { d, t -> rep.progress(label, d, t) }
        return if (link.isDirect) listOf(Sites.downloadDirect(link.url, dest, rep, prog))
        else Sites.download(link.url, dest, rep, prog)
    }

    private fun vpxFiles(stage: File) = stage.walkTopDown().filter { it.isFile && it.extension.equals("vpx", true) }.toList()
    private fun b2sFiles(dir: File) = dir.walkTopDown().filter { it.isFile && it.extension.equals("directb2s", true) }.toList()

    fun run(ctx: Context, r: CatalogRelease, rep: Reporter): InstallResult {
        val folder = sanitizeFolder(r.folderLabel)
        val work = File(ctx.cacheDir, "work/${System.currentTimeMillis()}")
        val stage = File(work, "stage")
        val warnings = mutableListOf<String>()
        val extras = mutableListOf<String>()
        try {
            stage.mkdirs()
            // 1) Table
            val tableLink = Catalog.pickFetchable(r.validLinks)
                ?: throw IllegalStateException("Esta mesa solo está en webs que esta app no puede descargar (${r.sites.joinToString()}).")
            val files = fetch(tableLink, File(work, "dl_table"), rep, "Mesa")
            val skipped = placeFiles(files, stage, work, rep)
            val vpxs = vpxFiles(stage)
            if (vpxs.isEmpty()) {
                throw IllegalStateException(
                    "La descarga no contenía ninguna mesa .vpx" + if (skipped.isNotEmpty()) " (archivos: ${skipped.joinToString()})" else ""
                )
            }
            val tableDir = vpxs.first().parentFile!!

            // 2) Backglass (skipped if the table pack already brought one)
            if (b2sFiles(stage).isEmpty() && r.validB2sLinks.isNotEmpty()) {
                val link = Catalog.pickFetchable(r.validB2sLinks)
                if (link == null) {
                    warnings.add("Backglass: solo está en ${r.validB2sLinks.first().site}, descárgalo desde la web")
                } else try {
                    rep.check()
                    val got = fetch(link, File(work, "dl_b2s"), rep, "Backglass")
                    var n = 0
                    for (f in got) {
                        when (Archives.classify(f)) {
                            Kind.B2S -> { f.copyTo(File(tableDir, f.name), true); n++ }
                            Kind.B2S_ARCHIVE, Kind.TABLE_ARCHIVE -> {
                                val x = File(work, "x_b2s_${f.name}")
                                Archives.extract(f, x, rep)
                                for (b in b2sFiles(x)) { b.copyTo(File(tableDir, b.name), true); n++ }
                            }
                            else -> {}
                        }
                    }
                    if (n == 0) warnings.add("Backglass: no se reconoció el archivo (${got.joinToString { it.name }})")
                    else extras.add("backglass")
                } catch (e: Exception) {
                    if (e is io.github.pablomgrela.pinballdl.net.CancelledError) throw e
                    warnings.add("Backglass: ${e.message}")
                }
            } else if (b2sFiles(stage).isNotEmpty()) {
                extras.add("backglass (incluido)")
            }
            renameLoneB2s(tableDir)

            // 3) ROMs: the exact name each table script asks for
            rep.log("Comprobando qué ROM necesita la mesa...")
            for (vpx in vpxs) {
                rep.check()
                val info = RomDetect.analyze(vpx)
                if (!info.usesPinmame) continue
                if (info.rom.isEmpty()) {
                    warnings.add("${vpx.name}: usa PinMAME pero no se pudo leer el nombre de la ROM")
                    continue
                }
                when (val res = installRom(ctx, r, vpx, info.rom, stage, work, rep)) {
                    null -> extras.add("ROM ${info.rom}")
                    else -> warnings.add("ROM ${info.rom}: $res")
                }
            }

            // 4) Save to Download/Pinball/<folder>/
            rep.check()
            val out = export(ctx, stage, folder, rep)
            val summary = "Guardada en Download/$ROOT/$folder" +
                if (extras.isNotEmpty()) " · " + extras.joinToString(" + ") else ""
            return InstallResult(out, warnings, summary)
        } finally {
            work.deleteRecursively()
        }
    }

    /** Puts downloaded table/ROM/B2S files into the stage. Returns names it did not recognise. */
    private fun placeFiles(files: List<File>, stage: File, work: File, rep: Reporter): List<String> {
        val skipped = mutableListOf<String>()
        val kinds = files.associateWith { Archives.classify(it) }
        // Tables first, so extras land next to the .vpx.
        for ((f, k) in kinds) {
            when (k) {
                Kind.VPX -> f.copyTo(File(stage, f.name), true)
                Kind.TABLE_ARCHIVE -> {
                    val x = File(work, "x_${f.name}")
                    Archives.extract(f, x, rep)
                    Archives.moveMerge(Archives.contentRoot(x), stage)
                    x.deleteRecursively()
                }
                else -> {}
            }
        }
        val dir = vpxFiles(stage).firstOrNull()?.parentFile ?: stage
        for ((f, k) in kinds) {
            when (k) {
                Kind.ROM_ZIP -> f.copyTo(File(dir, "pinmame/roms/${f.name}"), true)
                Kind.B2S -> f.copyTo(File(dir, f.name), true)
                Kind.VPX, Kind.TABLE_ARCHIVE -> {}
                else -> skipped.add(f.name)
            }
        }
        return skipped
    }

    /** VPX looks for the backglass by the table's name: Table.vpx -> Table.directb2s. */
    private fun renameLoneB2s(dir: File) {
        val vpx = dir.listFiles().orEmpty().filter { it.isFile && it.extension.equals("vpx", true) }
        val b2s = dir.listFiles().orEmpty().filter { it.isFile && it.extension.equals("directb2s", true) }
        if (vpx.size == 1 && b2s.size == 1 && !b2s[0].nameWithoutExtension.equals(vpx[0].nameWithoutExtension, true)) {
            b2s[0].renameTo(File(dir, vpx[0].nameWithoutExtension + ".directb2s"))
        }
    }

    /** Returns null on success, or why it could not be installed. */
    private fun installRom(
        ctx: Context, r: CatalogRelease, vpx: File, rom: String, stage: File, work: File, rep: Reporter,
    ): String? {
        val romsDir = File(vpx.parentFile, "pinmame/roms")
        val want = "$rom.zip".lowercase()
        if (romsDir.listFiles().orEmpty().any { it.name.lowercase() == want }) return null
        // 0) Packs often bundle the ROM in odd places ("rom color/godzilla/godzilla.zip").
        val bundled = stage.walkTopDown().firstOrNull {
            it.isFile && it.name.lowercase() == want && it.parentFile?.canonicalPath != romsDir.canonicalPath
        }
        if (bundled != null) {
            bundled.copyTo(File(romsDir, "$rom.zip"), true)
            installAltcolor(bundled.parentFile!!, vpx, rom)
            rep.log("ROM $rom venía dentro del pack")
            return null
        }
        // 1) Already downloaded with an earlier table
        Jobs.findDownloadedRom(rom)?.let { uri ->
            val ok = runCatching {
                ctx.contentResolver.openInputStream(Uri.parse(uri))!!.use { input ->
                    File(romsDir, "$rom.zip").also { it.parentFile?.mkdirs() }.outputStream().use { input.copyTo(it) }
                }
            }.isSuccess
            if (ok) {
                rep.log("ROM $rom copiada de una descarga anterior")
                return null
            }
        }
        // 2) Download the VPSdb ROM entry with that exact name
        val cands = r.validRomLinks.filter { it.label.equals(rom, true) } + Catalog.findRomLinks(CatalogRepo.releases, rom)
        val link = Catalog.pickFetchable(cands)
            ?: return if (cands.isNotEmpty()) "solo está en ${cands.first().site}, descárgala desde la web" else "no está en VPSdb"
        return try {
            val got = fetch(link, File(work, "dl_rom_$rom"), rep, "ROM $rom")
            val pool = mutableListOf<File>()
            for (f in got) {
                if (f.name.lowercase() != want && Archives.isArchive(f) && Archives.classify(f) != Kind.ROM_ZIP) {
                    val x = File(work, "x_rom_${f.name}")
                    runCatching { Archives.extract(f, x, rep) }
                    pool += x.walkTopDown().filter { it.isFile }
                } else pool += f
            }
            val exact = pool.firstOrNull { it.name.lowercase() == want }
            val roms = pool.filter { Archives.classify(it) == Kind.ROM_ZIP }
            val chosen = exact ?: roms.singleOrNull()
                ?: return "la descarga no contenía $rom.zip (${got.joinToString { it.name }})"
            chosen.copyTo(File(romsDir, "$rom.zip"), true)
            rep.log("ROM $rom descargada de ${link.site}")
            null
        } catch (e: io.github.pablomgrela.pinballdl.net.CancelledError) {
            throw e
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
    }

    /** Colour-DMD files (Serum .cRZ / VNI .pal+.vni) go to pinmame/altcolor/<rom>/. */
    private fun installAltcolor(srcDir: File, vpx: File, rom: String) {
        val files = srcDir.listFiles().orEmpty().filter { it.isFile && it.extension.lowercase() in ALTCOLOR_EXTS }
        if (files.isEmpty()) return
        val dest = File(vpx.parentFile, "pinmame/altcolor/$rom")
        files.forEach { it.copyTo(File(dest, it.name), true) }
    }

    // --- Saving to the public Download folder ------------------------------

    private fun likeEscape(s: String) = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private fun relDir(folder: String) = "${Environment.DIRECTORY_DOWNLOADS}/$ROOT/$folder/"

    /** Removes this app's earlier copy of the same table, so a re-download replaces it. */
    private fun deleteOld(cr: ContentResolver, folder: String) {
        runCatching {
            cr.delete(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? ESCAPE '\\'",
                arrayOf(likeEscape(relDir(folder)) + "%"),
            )
        }
    }

    private fun export(ctx: Context, stage: File, folder: String, rep: Reporter): List<OutFile> {
        val cr = ctx.contentResolver
        deleteOld(cr, folder)
        val files = stage.walkTopDown().filter { it.isFile && !it.name.startsWith(".") }.toList()
        val total = files.sumOf { it.length() }
        var done = 0L
        val out = mutableListOf<OutFile>()
        rep.log("Guardando en Download/$ROOT/$folder...")
        for (f in files) {
            rep.check()
            val rel = f.relativeTo(stage).invariantSeparatorsPath
            val dir = rel.substringBeforeLast('/', "")
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                put(MediaStore.MediaColumns.RELATIVE_PATH, relDir(folder) + if (dir.isEmpty()) "" else "$dir/")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Android no dejó crear ${f.name} en Descargas")
            try {
                cr.openOutputStream(uri)!!.use { os ->
                    f.inputStream().use { input ->
                        val buf = ByteArray(262144)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            os.write(buf, 0, n)
                            done += n
                            rep.progress("Guardando", done, total)
                        }
                    }
                }
                cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                runCatching { cr.delete(uri, null, null) }
                throw e
            }
            out.add(OutFile(uri.toString(), rel, f.length()))
        }
        return out
    }
}
