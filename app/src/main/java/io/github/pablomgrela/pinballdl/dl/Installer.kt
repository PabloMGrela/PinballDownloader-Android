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
            renameB2s(tableDir)?.let { extras.add(it) }

            // 3) ROMs: the exact name each table script asks for
            rep.log("Comprobando qué ROM necesita la mesa...")
            for (vpx in vpxs) {
                rep.check()
                val info = RomDetect.analyze(vpx)
                if (!info.usesPinmame) continue
                var rom = info.rom
                var note = ""
                if (rom.isEmpty()) {
                    // Script picks the ROM in a way we can't read: use VPSdb's ROMs for this table.
                    val cands = r.romNames
                    rom = RomDetect.findQuoted(vpx, cands) ?: cands.firstOrNull() ?: ""
                    if (rom.isEmpty()) {
                        warnings.add("${vpx.name}: usa PinMAME pero no se pudo leer el nombre de la ROM y VPSdb no lista ninguna. Usa «Añadir ROM».")
                        continue
                    }
                    note = if (cands.size > 1) " (elegida entre ${cands.joinToString()} según VPSdb; si no arranca, usa «Añadir ROM»)"
                    else " (según VPSdb)"
                    rep.log("El script no dice la ROM; uso $rom$note")
                }
                when (val res = installRom(ctx, r, vpx, rom, stage, work, rep)) {
                    null -> extras.add("ROM $rom$note")
                    else -> warnings.add("ROM $rom: $res. Puedes probar otra con «Añadir ROM».")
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

    /**
     * VPX looks for the backglass by the table's name: Table.vpx -> Table.directb2s.
     * With several backglasses and none named like the table, prefer a "FullDMD" one
     * (the plainest name, e.g. "b2s FullDMD" over "b2s FullDMD flashy"), else the plainest.
     * Returns a note for the summary, or null if nothing was renamed.
     */
    internal fun renameB2s(dir: File): String? {
        val vpx = dir.listFiles().orEmpty().filter { it.isFile && it.extension.equals("vpx", true) }
        val b2s = dir.listFiles().orEmpty().filter { it.isFile && it.extension.equals("directb2s", true) }
        if (vpx.size != 1 || b2s.isEmpty()) return null
        val stem = vpx[0].nameWithoutExtension
        if (b2s.any { it.nameWithoutExtension.equals(stem, true) }) return null
        val pick = b2s.filter { it.name.contains("fulldmd", true) }.minByOrNull { it.name.length }
            ?: b2s.minByOrNull { it.name.length }!!
        val target = File(dir, "$stem.directb2s")
        if (!pick.renameTo(target)) return null
        return if (b2s.size > 1) "backglass «${pick.nameWithoutExtension}» elegido entre ${b2s.size}" else null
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
        return try {
            downloadRomZip(rom, r.validRomLinks, work, rep).copyTo(File(romsDir, "$rom.zip"), true)
            null
        } catch (e: io.github.pablomgrela.pinballdl.net.CancelledError) {
            throw e
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
    }

    /** Downloads ROM [rom] from VPSdb links and returns the <rom>.zip file. Throws with the reason. */
    fun downloadRomZip(rom: String, preferred: List<CatalogLink>, work: File, rep: Reporter): File {
        val want = "$rom.zip".lowercase()
        val cands = preferred.filter { it.label.equals(rom, true) } + Catalog.findRomLinks(CatalogRepo.releases, rom)
        val link = Catalog.pickFetchable(cands)
            ?: throw IllegalStateException(
                if (cands.isNotEmpty()) "solo está en ${cands.first().site}, descárgala desde la web" else "no está en VPSdb"
            )
        val got = fetch(link, File(work, "dl_rom_$rom"), rep, "ROM $rom")
        val pool = mutableListOf<File>()
        for (f in got) {
            if (f.name.lowercase() != want && Archives.isArchive(f) && Archives.classify(f) != Kind.ROM_ZIP) {
                val x = File(work, "x_rom_${f.name}")
                runCatching { Archives.extract(f, x, rep) }
                pool += x.walkTopDown().filter { it.isFile }
            } else pool += f
        }
        val chosen = pool.firstOrNull { it.name.lowercase() == want }
            ?: pool.filter { Archives.classify(it) == Kind.ROM_ZIP }.singleOrNull()
            ?: throw IllegalStateException("la descarga no contenía $rom.zip (${got.joinToString { it.name }})")
        rep.log("ROM $rom descargada de ${link.site}")
        return chosen
    }

    /**
     * Adds ROM [rom] to a table that was already saved: downloads it and writes
     * Download/Pinball/<folder>/<table dir>/pinmame/roms/<rom>.zip. Returns the new file.
     */
    fun addRom(ctx: Context, job: Job, rom: String, rep: Reporter): OutFile {
        val folder = sanitizeFolder(job.title)
        val vpxRel = job.files.firstOrNull { it.relPath.endsWith(".vpx", true) }?.relPath ?: ""
        val tableDir = vpxRel.substringBeforeLast('/', "")
        val rel = (if (tableDir.isEmpty()) "" else "$tableDir/") + "pinmame/roms/$rom.zip"
        val work = File(ctx.cacheDir, "work/rom_${System.currentTimeMillis()}")
        try {
            val release = CatalogRepo.releases.find { it.fileId == job.fileId }
            val zip = Jobs.findDownloadedRom(rom)?.let { uri ->
                runCatching {
                    File(work, "$rom.zip").also { f ->
                        f.parentFile?.mkdirs()
                        ctx.contentResolver.openInputStream(Uri.parse(uri))!!.use { i -> f.outputStream().use { i.copyTo(it) } }
                    }
                }.getOrNull()
            } ?: downloadRomZip(rom, release?.validRomLinks ?: emptyList(), work, rep)
            val cr = ctx.contentResolver
            // Replace an earlier copy of this ROM in the folder, if we made one.
            job.files.filter { it.relPath.equals(rel, true) }.forEach { runCatching { cr.delete(Uri.parse(it.uri), null, null) } }
            return saveFile(ctx, zip, folder, rel, rep)
        } finally {
            work.deleteRecursively()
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
            out.add(saveFile(ctx, f, folder, rel, rep) { n -> done += n; rep.progress("Guardando", done, total) })
        }
        return out
    }

    /** Writes [f] to Download/Pinball/<folder>/<rel> through MediaStore. */
    private fun saveFile(
        ctx: Context, f: File, folder: String, rel: String, rep: Reporter, onBytes: (Int) -> Unit = {},
    ): OutFile {
        val cr = ctx.contentResolver
        val dir = rel.substringBeforeLast('/', "")
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, rel.substringAfterLast('/'))
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, relDir(folder) + if (dir.isEmpty()) "" else "$dir/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Android no dejó crear ${rel.substringAfterLast('/')} en Descargas")
        try {
            cr.openOutputStream(uri)!!.use { os ->
                f.inputStream().use { input ->
                    val buf = ByteArray(262144)
                    while (true) {
                        rep.check()
                        val n = input.read(buf)
                        if (n < 0) break
                        os.write(buf, 0, n)
                        onBytes(n)
                    }
                }
            }
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            runCatching { cr.delete(uri, null, null) }
            throw e
        }
        return OutFile(uri.toString(), rel, f.length())
    }
}
