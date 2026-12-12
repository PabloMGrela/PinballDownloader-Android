package io.github.pablomgrela.pinballdl.dl

import android.content.Context
import io.github.pablomgrela.pinballdl.catalog.CatalogRelease
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

enum class JobState { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

data class Job(
    val id: Long,
    val title: String,
    val fileId: String,
    val firstUrl: String,
    val state: JobState = JobState.QUEUED,
    /** 0..1, or null while the size is unknown. */
    val progress: Float? = null,
    val status: String = "En cola",
    val files: List<OutFile> = emptyList(),
    val warnings: List<String> = emptyList(),
    val error: String? = null,
    /** How many times it was started (to stop resuming a job that keeps getting killed). */
    val attempts: Int = 0,
) {
    val active get() = state == JobState.QUEUED || state == JobState.RUNNING
}

/** Download queue + history (finished jobs are kept in jobs.json). */
object Jobs {
    private val _state = MutableStateFlow<List<Job>>(emptyList())
    val state: StateFlow<List<Job>> = _state
    private val releases = ConcurrentHashMap<Long, CatalogRelease>()
    private val cancelled = ConcurrentHashMap.newKeySet<Long>()
    private lateinit var file: File

    fun init(ctx: Context) {
        file = File(ctx.filesDir, "jobs.json")
        // Jobs that were queued or running when the app was killed are resumed
        // (from scratch), unless they already failed that way several times.
        _state.value = load().map { j ->
            when {
                !j.active -> j
                j.attempts >= 3 -> j.copy(
                    state = JobState.FAILED, progress = null,
                    error = "Se interrumpió varias veces (el sistema cerró la app). Revisa los ajustes de batería y pulsa Reintentar.",
                )
                else -> j.copy(state = JobState.QUEUED, progress = null, status = "Reanudando tras un cierre de la app…")
            }
        }
        save()
    }

    fun hasPending(): Boolean = _state.value.any { it.state == JobState.QUEUED }

    fun enqueue(r: CatalogRelease): Job {
        val job = Job(
            id = System.currentTimeMillis(),
            title = r.folderLabel,
            fileId = r.fileId,
            firstUrl = r.validLinks.firstOrNull()?.url ?: "",
        )
        releases[job.id] = r
        _state.update { it + job }
        save()
        return job
    }

    fun release(id: Long): CatalogRelease? = releases[id]

    fun next(): Job? = _state.value.firstOrNull { it.state == JobState.QUEUED }

    fun update(id: Long, f: (Job) -> Job) {
        _state.update { list -> list.map { if (it.id == id) f(it) else it } }
    }

    fun cancel(id: Long) {
        cancelled.add(id)
        update(id) { if (it.state == JobState.QUEUED) it.copy(state = JobState.CANCELLED, status = "Cancelada") else it }
        save()
    }

    fun isCancelled(id: Long) = id in cancelled

    fun remove(id: Long) {
        releases.remove(id)
        _state.update { list -> list.filter { it.id != id || it.active } }
        save()
    }

    fun clearFinished() {
        _state.update { list -> list.filter { it.active } }
        save()
    }

    /** A ROM saved by an earlier download (content:// uri), to copy instead of downloading again. */
    fun findDownloadedRom(rom: String): String? {
        val want = "pinmame/roms/$rom.zip"
        return _state.value.asSequence().filter { it.state == JobState.DONE }
            .flatMap { it.files }.firstOrNull { it.relPath.endsWith(want, ignoreCase = true) }?.uri
    }

    // --- persistence -------------------------------------------------------

    @Synchronized
    fun save() {
        val arr = JSONArray()
        for (j in _state.value) {
            arr.put(
                JSONObject()
                    .put("id", j.id).put("title", j.title).put("fileId", j.fileId).put("firstUrl", j.firstUrl)
                    .put("state", j.state.name).put("status", j.status).put("error", j.error ?: "")
                    .put("attempts", j.attempts)
                    .put("warnings", JSONArray(j.warnings))
                    .put("files", JSONArray().apply {
                        j.files.forEach { put(JSONObject().put("uri", it.uri).put("rel", it.relPath).put("size", it.size)) }
                    })
            )
        }
        runCatching { file.writeText(arr.toString()) }
    }

    private fun load(): List<Job> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val files = o.optJSONArray("files") ?: JSONArray()
            val warns = o.optJSONArray("warnings") ?: JSONArray()
            Job(
                id = o.getLong("id"),
                title = o.getString("title"),
                fileId = o.optString("fileId"),
                firstUrl = o.optString("firstUrl"),
                state = runCatching { JobState.valueOf(o.getString("state")) }.getOrDefault(JobState.FAILED),
                progress = 1f,
                attempts = o.optInt("attempts"),
                status = o.optString("status"),
                error = o.optString("error").ifEmpty { null },
                warnings = (0 until warns.length()).map { warns.getString(it) },
                files = (0 until files.length()).map {
                    val f = files.getJSONObject(it)
                    OutFile(f.getString("uri"), f.getString("rel"), f.optLong("size"))
                },
            )
        }
    }.getOrDefault(emptyList())
}
