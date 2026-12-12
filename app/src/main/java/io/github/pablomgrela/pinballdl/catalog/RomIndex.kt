package io.github.pablomgrela.pinballdl.catalog

import io.github.pablomgrela.pinballdl.net.Credentials
import io.github.pablomgrela.pinballdl.net.Http
import io.github.pablomgrela.pinballdl.net.Reporter
import io.github.pablomgrela.pinballdl.net.Sites
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Index of the VPForums "ROMs" download category (~1,500 files named like
 * "Addams Family (L-5) - ROM - taf_l5.zip"). VPSdb only knows ~660 ROM names; this adds
 * ~1,000 more. Built once with the user's VPForums session and refreshed weekly.
 */
object RomIndex {
    data class Entry(val name: String, val title: String, val id: String) {
        val url get() = "https://www.vpforums.org/index.php?app=downloads&showfile=$id"
        fun link() = CatalogLink(url, "VPForums", isDirect = false, broken = false, label = name)
    }

    data class State(val count: Int = 0, val builtAt: Long = 0, val building: Boolean = false, val message: String = "")

    private const val CATEGORY = "https://www.vpforums.org/index.php?app=downloads&showcat=9"
    private const val SITE = "VPForums"
    private const val MAX_AGE = 7L * 24 * 3600 * 1000
    private val ROW_RE = Regex("""showfile=(\d+)['"][^>]*?title=['"]View file named ([^'"]+)['"]""")
    private val NAME_RE = Regex("""-\s*ROM\s*-\s*([A-Za-z0-9_\-]+)\.zip\s*$""", RegexOption.IGNORE_CASE)
    private val ST_RE = Regex("""showcat=9[^'"]*?&st=(\d+)""")

    val state = MutableStateFlow(State())

    @Volatile
    private var entries: Map<String, Entry> = emptyMap()
    private val lock = Any()

    private fun file(dir: File) = File(dir, "vpforums_roms.json")

    fun load(dir: File) {
        if (entries.isNotEmpty()) return
        runCatching {
            val o = JSONObject(file(dir).readText())
            val arr = o.getJSONArray("entries")
            val map = LinkedHashMap<String, Entry>()
            for (i in 0 until arr.length()) {
                val e = arr.getJSONObject(i)
                val en = Entry(e.getString("name"), e.getString("title"), e.getString("id"))
                map.putIfAbsent(en.name.lowercase(), en)
            }
            entries = map
            state.value = State(map.size, o.optLong("builtAt"))
        }
    }

    val isStale: Boolean get() = entries.isEmpty() || System.currentTimeMillis() - state.value.builtAt > MAX_AGE

    /** Builds (or refreshes) the index if it is missing/stale and there is a VPForums account. */
    fun ensure(dir: File, rep: Reporter = Reporter(), force: Boolean = false): Boolean {
        load(dir)
        if (!force && !isStale) return true
        if (!Credentials.has(SITE)) return entries.isNotEmpty()
        return runCatching { build(dir, rep) }.isSuccess || entries.isNotEmpty()
    }

    private fun parse(page: String): List<Pair<String, String>> =
        ROW_RE.findAll(page.replace("&amp;", "&")).map { it.groupValues[1] to it.groupValues[2].trim() }.toList()

    fun build(dir: File, rep: Reporter = Reporter()) {
        synchronized(lock) {
            if (!isStale && state.value.builtAt > System.currentTimeMillis() - 60_000) return
            state.value = state.value.copy(building = true, message = "")
            try {
                rep.log("Leyendo la lista de ROMs de VPForums (la primera vez tarda ~1 min)...")
                val client = Sites.forSite(SITE)!!
                val (first, _) = client.getPage(CATEGORY, rep) // logs in if needed
                val maxSt = ST_RE.findAll(first.replace("&amp;", "&")).maxOfOrNull { it.groupValues[1].toInt() } ?: 0
                val rows = LinkedHashMap<String, String>()
                parse(first).forEach { (id, t) -> rows.putIfAbsent(id, t) }
                val pool = Executors.newFixedThreadPool(4)
                try {
                    val futures: List<Future<List<Pair<String, String>>>> = (10..maxSt step 10).map { st ->
                        pool.submit<List<Pair<String, String>>> {
                            var out = emptyList<Pair<String, String>>()
                            for (attempt in 1..3) {
                                rep.check()
                                val r = runCatching { parse(Http.text("$CATEGORY&st=$st").first) }
                                if (r.isSuccess) { out = r.getOrThrow(); break }
                                Thread.sleep(1500L * attempt)
                            }
                            out
                        }
                    }
                    futures.forEachIndexed { i, f ->
                        f.get().forEach { (id, t) -> rows.putIfAbsent(id, t) }
                        rep.progress("ROMs de VPForums", (i + 1).toLong(), futures.size.toLong())
                    }
                } finally {
                    pool.shutdownNow()
                }
                val map = LinkedHashMap<String, Entry>()
                for ((id, title) in rows) {
                    val name = NAME_RE.find(title)?.groupValues?.get(1) ?: continue
                    map.putIfAbsent(name.lowercase(), Entry(name, title, id))
                }
                if (map.size < 100) throw IllegalStateException("VPForums devolvió muy pocas ROMs (${map.size}); ¿cambió la web?")
                val now = System.currentTimeMillis()
                val arr = JSONArray()
                map.values.forEach { arr.put(JSONObject().put("name", it.name).put("title", it.title).put("id", it.id)) }
                file(dir).writeText(JSONObject().put("builtAt", now).put("entries", arr).toString())
                entries = map
                state.value = State(map.size, now)
                rep.log("Índice de VPForums: ${map.size} ROMs")
            } catch (e: Exception) {
                state.value = state.value.copy(building = false, message = "No se pudo leer VPForums: ${e.message}")
                throw e
            }
        }
    }

    fun find(rom: String): Entry? = entries[rom.lowercase()]

    /** ROM names or titles containing [q]: (rom name, title). */
    fun search(q: String, limit: Int = 30): List<Pair<String, String>> {
        val n = q.trim().lowercase()
        if (n.isEmpty()) return emptyList()
        return entries.values.asSequence()
            .filter { n in it.name.lowercase() || n in it.title.lowercase() }
            .sortedBy { !it.name.lowercase().startsWith(n) }
            .take(limit).map { it.name to it.title.substringBefore(" - ROM -") }.toList()
    }
}
