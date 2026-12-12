package io.github.pablomgrela.pinballdl.catalog

import android.content.Context
import io.github.pablomgrela.pinballdl.net.Http
import io.github.pablomgrela.pinballdl.net.Sites
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/* VPSdb catalog: download, cache, parse and search. Port of pinball_catalog.py. */

data class CatalogLink(
    val url: String,
    val site: String,
    val isDirect: Boolean,
    val broken: Boolean = false,
    /** For ROM links: PinMAME ROM name (VPSdb "version", e.g. "ij_l7"). */
    val label: String = "",
)

data class CatalogRelease(
    val gameId: String,
    val fileId: String,
    val gameName: String,
    val manufacturer: String,
    val year: String,
    val gameType: String,
    val themes: List<String>,
    val tableFormat: String,
    val version: String,
    val authors: List<String>,
    val features: List<String>,
    val comment: String,
    val imgUrl: String,
    val updatedAt: Long,
    val links: List<CatalogLink>,
    val romLinks: List<CatalogLink>,
    val b2sLinks: List<CatalogLink>,
    val pupLinks: List<CatalogLink>,
) {
    val isVpx: Boolean get() = tableFormat.equals("VPX", ignoreCase = true)

    val isVpw: Boolean by lazy {
        val hay = (authors + features + comment).joinToString(" ").lowercase()
        "vpw" in hay || "vpin workshop" in hay || "vpinworkshop" in hay
    }

    /** "yes" (VPSdb lists ROMs), "maybe" (solid-state, none listed), "no". */
    val romHint: String
        get() = when {
            romLinks.isNotEmpty() -> "yes"
            gameType.equals("SS", ignoreCase = true) -> "maybe"
            else -> "no"
        }

    val validLinks: List<CatalogLink> get() = links.filter { !it.broken }
    val validRomLinks: List<CatalogLink> get() = romLinks.filter { !it.broken }
    val validB2sLinks: List<CatalogLink> get() = b2sLinks.filter { !it.broken }

    val romNames: List<String> get() = validRomLinks.map { it.label }.filter { it.isNotEmpty() }.distinct()

    val needsPup: Boolean by lazy {
        pupLinks.isNotEmpty() ||
            Regex("""\b(pup[\s\-]?pack|pinup|pupdmd)\b""").containsMatchIn((features + comment).joinToString(" ").lowercase())
    }

    val hasDirectDownload: Boolean get() = links.any { it.isDirect && !it.broken }
    val sites: List<String> get() = validLinks.map { it.site }.distinct()

    /** Can this app fetch the table without a browser? */
    val fetchable: Boolean by lazy { Catalog.pickFetchable(validLinks) != null }

    val authorsStr: String
        get() = authors.take(4).joinToString(", ") + if (authors.size > 4) "…" else ""

    val badges: List<String>
        get() = buildList {
            add(tableFormat.uppercase().ifEmpty { "?" })
            if (isVpw) add("VPW")
            add(
                when (romHint) {
                    "yes" -> "ROM"
                    "maybe" -> "ROM?"
                    else -> "Sin ROM"
                }
            )
            if (validB2sLinks.isNotEmpty() || features.any { it.contains("B2S", true) }) add("B2S")
            if (needsPup) add("PuP")
        }

    val folderLabel: String
        get() = if (manufacturer.isNotEmpty() || year.isNotEmpty()) {
            "$gameName (${listOf(manufacturer, year).filter { it.isNotEmpty() }.joinToString(" ")})"
        } else gameName

    val searchBlob: String by lazy {
        (listOf(gameName, manufacturer, year) + authors + themes + features + listOf(version, comment) + romNames +
            if (isVpw) listOf("vpw") else emptyList()).joinToString(" ").lowercase()
    }
}

data class Filters(
    val query: String = "",
    val site: String = "Todas",
    val onlyFetchable: Boolean = true,
    val onlyVpw: Boolean = false,
    val noPup: Boolean = false,
    val noRom: Boolean = false,
    val sort: String = "updated",
)

object Catalog {
    val SITE_FILTERS = listOf("Todas", "VPUniverse", "VPForums", "GitHub", "Descarga directa")
    val SORTS = listOf("updated" to "Recientes", "name" to "Nombre", "year" to "Año", "vpw" to "VPW primero")

    private val DIRECT_EXTS = listOf(".vpx", ".zip", ".7z", ".rar", ".directb2s")

    /** (site name, is directly downloadable) */
    fun classifyUrl(url: String): Pair<String, Boolean> {
        val u = url.trim().toHttpUrlOrNull() ?: return "Otra web" to false
        val host = u.host.lowercase()
        val path = u.encodedPath.lowercase()
        val query = (u.encodedQuery ?: "").lowercase()
        val directExt = DIRECT_EXTS.any { path.endsWith(it) }
        return when {
            "vpuniverse.com" in host -> "VPUniverse" to false
            "vpforums.org" in host -> "VPForums" to false
            "pinballnirvana.com" in host -> "Pinball Nirvana" to false
            "vpinball.com" in host -> "VPinball" to false
            "github.com" in host || "raw.githubusercontent.com" in host ->
                "GitHub" to ("raw.githubusercontent.com" in host || "/releases/download/" in path || directExt)
            "archive.org" in host -> "Internet Archive" to ("/download/" in path && directExt)
            "mega.nz" in host || "mega.co.nz" in host -> "Mega" to false
            "drive.google.com" in host || "docs.google.com" in host -> "Google Drive" to false
            "dropbox.com" in host -> "Dropbox" to ("dl=1" in query && directExt)
            "vpinworkshop" in host -> "VPinWorkshop" to directExt
            else -> host.removePrefix("www.").ifEmpty { "Otra web" } to directExt
        }
    }

    /** Every link this app can fetch, best first: direct files, then the account sites. */
    fun fetchableLinks(links: List<CatalogLink>): List<CatalogLink> {
        val ok = links.filter { !it.broken }
        return (ok.filter { it.isDirect } + Sites.SUPPORTED.flatMap { site -> ok.filter { !it.isDirect && it.site == site } })
            .distinctBy { it.url }
    }

    /** Best link this app can fetch: a direct file first, then the account sites. */
    fun pickFetchable(links: List<CatalogLink>): CatalogLink? {
        links.firstOrNull { it.isDirect && !it.broken }?.let { return it }
        for (site in Sites.SUPPORTED) {
            links.firstOrNull { it.site == site && !it.broken }?.let { return it }
        }
        return null
    }

    // --- parsing -----------------------------------------------------------

    private fun str(o: JSONObject, k: String): String =
        if (!o.has(k) || o.isNull(k)) "" else o.get(k).toString().trim()

    private fun strList(v: Any?): List<String> = when (v) {
        is JSONArray -> (0 until v.length()).mapNotNull { i ->
            val x = v.opt(i)
            if (x is String || x is Number) x.toString().trim().ifEmpty { null } else null
        }
        is String -> if (v.isNotBlank()) listOf(v.trim()) else emptyList()
        else -> emptyList()
    }

    private fun ts(v: Any?): Long = when (v) {
        is Number -> v.toLong()
        is String -> v.trim().toLongOrNull() ?: 0L
        else -> 0L
    }

    private fun extractLinks(o: JSONObject?, label: String = ""): List<CatalogLink> {
        if (o == null) return emptyList()
        val out = mutableListOf<CatalogLink>()
        val seen = mutableSetOf<String>()
        fun add(raw: Any?, broken: Boolean) {
            val u = (raw as? String)?.trim() ?: return
            if (!u.startsWith("http://") && !u.startsWith("https://")) return
            if (!seen.add(u)) return
            val (site, direct) = classifyUrl(u)
            out.add(CatalogLink(u, site, direct, broken, label))
        }
        for (field in listOf("urls", "links")) {
            when (val arr = o.opt(field)) {
                is JSONArray -> for (i in 0 until arr.length()) {
                    when (val item = arr.opt(i)) {
                        is String -> add(item, false)
                        is JSONObject -> add(item.opt("url"), item.optBoolean("broken", false))
                    }
                }
                is String -> add(arr, false)
            }
        }
        if (o.opt("url") is String) add(o.opt("url"), o.optBoolean("broken", false))
        return out
    }

    private fun objects(arr: JSONArray?): List<JSONObject> =
        if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }

    fun parse(text: String): List<CatalogRelease> {
        val root = text.trim()
        val games = if (root.startsWith("{")) JSONObject(root).optJSONArray("games") ?: JSONArray() else JSONArray(root)
        val out = ArrayList<CatalogRelease>(games.length() * 2)
        for (g in objects(games)) {
            val gname = str(g, "name")
            if (gname.isEmpty()) continue
            val gameImg = str(g, "imgUrl")
            val romLinks = objects(g.optJSONArray("romFiles")).flatMap { extractLinks(it, str(it, "version")) }
            val b2sLinks = objects(g.optJSONArray("b2sFiles")).flatMap { extractLinks(it) }
            val pupLinks = objects(g.optJSONArray("pupPackFiles")).flatMap { extractLinks(it) }
            for (tf in objects(g.optJSONArray("tableFiles"))) {
                val links = extractLinks(tf)
                if (links.isEmpty()) continue
                var fmt = str(tf, "tableFormat")
                if (fmt.isEmpty()) {
                    val joined = links.joinToString(" ") { it.url }.lowercase()
                    if (".vpx" in joined || "vpx" in str(tf, "comment").lowercase()) fmt = "VPX"
                }
                out.add(
                    CatalogRelease(
                        gameId = str(g, "id"),
                        fileId = str(tf, "id"),
                        gameName = gname,
                        manufacturer = str(g, "manufacturer"),
                        year = str(g, "year"),
                        gameType = str(g, "type"),
                        themes = strList(g.opt("theme")),
                        tableFormat = fmt,
                        version = str(tf, "version"),
                        authors = strList(tf.opt("authors")),
                        features = strList(tf.opt("features")),
                        comment = str(tf, "comment"),
                        imgUrl = str(tf, "imgUrl").ifEmpty { gameImg },
                        updatedAt = maxOf(ts(tf.opt("updatedAt")), ts(tf.opt("createdAt")), ts(g.opt("updatedAt"))),
                        links = links,
                        romLinks = romLinks,
                        b2sLinks = b2sLinks,
                        pupLinks = pupLinks,
                    )
                )
            }
        }
        return out
    }

    // --- search ------------------------------------------------------------

    fun search(releases: List<CatalogRelease>, f: Filters, limit: Int = 300): Pair<List<CatalogRelease>, Int> {
        val tokens = f.query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val matched = releases.filter { r ->
            r.isVpx && r.validLinks.isNotEmpty() &&
                (!f.onlyFetchable || r.fetchable) &&
                (!f.onlyVpw || r.isVpw) &&
                (!f.noPup || !r.needsPup) &&
                (!f.noRom || r.romHint == "no") &&
                when (f.site) {
                    "Todas" -> true
                    "Descarga directa" -> r.hasDirectDownload
                    else -> f.site in r.sites
                } &&
                (tokens.isEmpty() || r.searchBlob.let { b -> tokens.all { it in b } })
        }
        val sorted = when (f.sort) {
            "name" -> matched.sortedWith(compareBy<CatalogRelease> { it.gameName.lowercase() }.thenByDescending { it.updatedAt })
            "year" -> matched.sortedWith(compareByDescending<CatalogRelease> { it.year.toIntOrNull() ?: 0 }.thenBy { it.gameName.lowercase() })
            "vpw" -> matched.sortedWith(compareBy<CatalogRelease> { !it.isVpw }.thenByDescending { it.updatedAt })
            else -> matched.sortedWith(compareByDescending<CatalogRelease> { it.updatedAt }.thenBy { !it.isVpw })
        }
        return sorted.take(limit) to sorted.size
    }

    /** ROM names containing [q] (e.g. "mm_" or "addams"), with the game each belongs to. */
    fun searchRoms(releases: List<CatalogRelease>, q: String, limit: Int = 30): List<Pair<String, String>> {
        val needle = q.trim().lowercase()
        if (needle.isEmpty()) return emptyList()
        val out = LinkedHashMap<String, String>()
        for (r in releases) for (name in r.romNames) {
            if (out.size >= limit) break
            if (name.lowercase() !in out.keys.map { it.lowercase() } &&
                (needle in name.lowercase() || needle in r.gameName.lowercase())
            ) out[name] = r.gameName
        }
        return out.map { it.key to it.value }.sortedBy { !it.first.lowercase().startsWith(needle) }
    }

    /** All catalog links for a PinMAME ROM name (case-insensitive), from any game. */
    fun findRomLinks(releases: List<CatalogRelease>, rom: String): List<CatalogLink> {
        val seen = mutableSetOf<String>()
        val out = mutableListOf<CatalogLink>()
        for (r in releases) for (l in r.validRomLinks) {
            if (l.label.equals(rom, ignoreCase = true) && seen.add(l.url)) out.add(l)
        }
        return out
    }
}

/** In-memory catalog + on-disk cache of vpsdb.json. */
object CatalogRepo {
    private const val URL = "https://virtualpinballspreadsheet.github.io/vps-db/db/vpsdb.json"
    private val LAST_UPDATED = listOf(
        "https://virtualpinballspreadsheet.github.io/vps-db/db/lastUpdated.json",
        "https://virtualpinballspreadsheet.github.io/vps-db/lastUpdated.json",
    )

    @Volatile
    var releases: List<CatalogRelease> = emptyList()
        private set

    private fun file(ctx: Context) = File(ctx.filesDir, "vpsdb.json")
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("catalog", Context.MODE_PRIVATE)

    fun fetchedAt(ctx: Context): Long = prefs(ctx).getLong("fetchedAt", 0L)

    fun loadCached(ctx: Context): List<CatalogRelease> {
        val f = file(ctx)
        if (releases.isEmpty() && f.isFile) {
            releases = runCatching { Catalog.parse(f.readText()) }.getOrDefault(emptyList())
        }
        return releases
    }

    private fun get(url: String): String {
        val req = Request.Builder().url(url).header("User-Agent", Http.APP_AGENT).build()
        Http.plain.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code} en $url")
            return r.body?.string() ?: ""
        }
    }

    /** Refreshes the cache if VPSdb changed (or forced). Returns true if new data was loaded. */
    fun update(ctx: Context, force: Boolean = false): Boolean {
        val p = prefs(ctx)
        val f = file(ctx)
        val remote = LAST_UPDATED.firstNotNullOfOrNull { u -> runCatching { get(u).trim() }.getOrNull()?.ifEmpty { null } }
        if (!force && f.isFile && f.length() > 100_000) {
            val age = System.currentTimeMillis() - p.getLong("fetchedAt", 0L)
            if (remote != null && remote == p.getString("stamp", "")) return false
            if (remote == null && age < 86_400_000L) return false
        }
        val text = get(URL)
        if (text.length < 10_000) throw IOException("Respuesta inesperadamente pequeña al descargar VPSdb.")
        val parsed = Catalog.parse(text)
        val tmp = File(ctx.filesDir, "vpsdb.json.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) throw IOException("No se pudo guardar el catálogo.")
        p.edit().putLong("fetchedAt", System.currentTimeMillis()).putString("stamp", remote ?: "").apply()
        releases = parsed
        return true
    }
}
