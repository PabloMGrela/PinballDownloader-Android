package io.github.pablomgrela.pinballdl.ui

import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.pablomgrela.pinballdl.catalog.Catalog
import io.github.pablomgrela.pinballdl.catalog.CatalogRelease
import io.github.pablomgrela.pinballdl.catalog.CatalogRepo
import io.github.pablomgrela.pinballdl.catalog.Filters
import io.github.pablomgrela.pinballdl.dl.DownloadService
import io.github.pablomgrela.pinballdl.dl.Job
import io.github.pablomgrela.pinballdl.dl.Jobs
import io.github.pablomgrela.pinballdl.net.Credentials
import io.github.pablomgrela.pinballdl.net.Sites
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class CatalogState(
    val loading: Boolean = true,
    val count: Int = 0,
    val fetchedAt: Long = 0,
    val message: String = "",
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx: Context get() = getApplication()

    val catalog = MutableStateFlow(CatalogState())
    val filters = MutableStateFlow(Filters())
    /** null until the first search over a loaded catalog has finished. */
    val results = MutableStateFlow<Pair<List<CatalogRelease>, Int>?>(null)
    private val releases = MutableStateFlow<List<CatalogRelease>>(emptyList())

    /** Job id -> status while a ROM is being added to it. */
    val romBusy = MutableStateFlow<Map<Long, String>>(emptyMap())

    /** Job id whose ZIP is being prepared for sharing. */
    val zipping = MutableStateFlow<Long?>(null)

    init {
        viewModelScope.launch(Dispatchers.Default) {
            combine(releases, filters) { r, f -> r to f }.collectLatest { (r, f) ->
                if (r.isEmpty()) return@collectLatest
                delay(150)
                results.value = Catalog.search(r, f)
            }
        }
        refreshCatalog(force = false)
    }

    fun setFilters(f: Filters) {
        filters.value = f
    }

    fun refreshCatalog(force: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            catalog.value = catalog.value.copy(loading = true, message = "")
            if (releases.value.isEmpty()) releases.value = CatalogRepo.loadCached(ctx)
            var msg = ""
            try {
                if (CatalogRepo.update(ctx, force)) releases.value = CatalogRepo.releases
            } catch (e: Exception) {
                msg = "No se pudo actualizar el catálogo: ${e.message}"
            }
            catalog.value = CatalogState(false, releases.value.size, CatalogRepo.fetchedAt(ctx), msg)
        }
    }

    /** Account sites this release will need that have no saved account yet. */
    fun missingCredentials(r: CatalogRelease): List<String> {
        val links = listOfNotNull(
            Catalog.pickFetchable(r.validLinks),
            Catalog.pickFetchable(r.validRomLinks),
            Catalog.pickFetchable(r.validB2sLinks),
        )
        return links.map { it.site }.filter { it in Sites.SUPPORTED && !Credentials.has(it) }.distinct()
    }

    fun enqueue(r: CatalogRelease) {
        Jobs.enqueue(r)
        DownloadService.start(ctx)
    }

    fun retry(job: Job): Boolean {
        val r = CatalogRepo.releases.find { it.fileId == job.fileId } ?: return false
        Jobs.remove(job.id)
        enqueue(r)
        return true
    }

    /** Saves the account and tries to log in. Returns (ok, message). */
    suspend fun saveAndTest(site: String, user: String, password: String): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            Credentials.set(site, user, password)
            if (user.isBlank() || password.isEmpty()) return@withContext false to "Cuenta borrada"
            val c = Sites.forSite(site) ?: return@withContext false to "Web desconocida"
            try {
                c.login()
                if (c.checkSession()) true to "Sesión iniciada correctamente"
                else false to "El login respondió, pero la sesión no se mantiene"
            } catch (e: Exception) {
                false to (e.message ?: e.toString())
            }
        }

    // --- adding a ROM by name -----------------------------------------------

    fun romSuggestions(job: Job): List<String> =
        CatalogRepo.releases.find { it.fileId == job.fileId }?.romNames ?: emptyList()

    fun searchRoms(q: String): List<Pair<String, String>> = Catalog.searchRoms(CatalogRepo.releases, q)

    fun addRom(activity: Context, job: Job, rom: String) {
        val name = rom.trim().removeSuffix(".zip")
        if (name.isEmpty() || job.id in romBusy.value) return
        romBusy.value = romBusy.value + (job.id to "Buscando $name…")
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val rep = io.github.pablomgrela.pinballdl.net.Reporter(
                        log = { m -> romBusy.value = romBusy.value + (job.id to m) },
                        progress = { _, d, t ->
                            romBusy.value = romBusy.value + (job.id to
                                if (t > 0) "ROM $name: ${d * 100 / t}%" else "ROM $name: ${d / 1024} KB")
                        },
                    )
                    io.github.pablomgrela.pinballdl.dl.Installer.addRom(ctx, job, name, rep)
                }
            }
            romBusy.value = romBusy.value - job.id
            res.onSuccess { f ->
                Jobs.update(job.id) { j ->
                    j.copy(
                        files = j.files.filter { !it.relPath.equals(f.relPath, true) } + f,
                        warnings = j.warnings.filter { "ROM" !in it },
                        status = j.status + " · ROM $name añadida",
                    )
                }
                Jobs.save()
                android.widget.Toast.makeText(activity, "ROM $name añadida a ${job.title}", android.widget.Toast.LENGTH_SHORT).show()
            }.onFailure {
                android.widget.Toast.makeText(activity, "No se pudo añadir $name: ${it.message}", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    // --- sharing -----------------------------------------------------------

    /** Opens the system share menu for all files of a download, with no type filter. */
    fun shareFiles(activity: Context, title: String, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        intent.type = "*/*"
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = ClipData.newRawUri(title, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        activity.startActivity(Intent.createChooser(intent, "Compartir $title"))
    }

    /** Zips the table folder (keeping pinmame/roms/...) and shares that single file. */
    fun shareZip(activity: Context, job: Job) {
        if (zipping.value != null) return
        zipping.value = job.id
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(ctx.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
                    val safe = io.github.pablomgrela.pinballdl.dl.Installer.sanitizeFolder(job.title)
                    val zip = File(dir, "$safe.zip")
                    ZipOutputStream(zip.outputStream().buffered(1 shl 20)).use { zos ->
                        zos.setLevel(1)
                        for (f in job.files) {
                            zos.putNextEntry(ZipEntry("$safe/${f.relPath}"))
                            ctx.contentResolver.openInputStream(Uri.parse(f.uri))!!.use { it.copyTo(zos, 1 shl 18) }
                            zos.closeEntry()
                        }
                    }
                    FileProvider.getUriForFile(ctx, ctx.packageName + ".files", zip)
                }
            }
            zipping.value = null
            result.onSuccess { shareFiles(activity, job.title, listOf(it)) }
                .onFailure {
                    android.widget.Toast.makeText(
                        activity, "No se pudo preparar el ZIP: ${it.message}", android.widget.Toast.LENGTH_LONG
                    ).show()
                }
        }
    }
}
