package io.github.pablomgrela.pinballdl.net

import android.content.Context
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Progress callback: (bytesDone, bytesTotal or 0 if unknown). */
typealias Progress = (Long, Long) -> Unit

class CancelledError : Exception("Cancelado")

/** Lets long operations report status and notice cancellation. */
class Reporter(
    val log: (String) -> Unit = {},
    val progress: (label: String, done: Long, total: Long) -> Unit = { _, _, _ -> },
    val cancelled: () -> Boolean = { false },
) {
    fun check() {
        if (cancelled()) throw CancelledError()
    }

    fun sleep(seconds: Int) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            check()
            Thread.sleep(250)
        }
    }
}

object Http {
    // Browser-like UA: both sites sit behind Cloudflare, which rejects odd user agents.
    const val USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64; rv:128.0) Gecko/20100101 Firefox/128.0"
    const val APP_AGENT = "PinballDownloader/0.1 (Android)"

    lateinit var jar: SessionCookieJar
        private set
    lateinit var client: OkHttpClient
        private set

    /** Client without cookies, for public files (VPSdb, GitHub...). */
    val plain: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    fun init(ctx: Context) = init(PersistentCookieJar(ctx))

    fun init(cookieJar: SessionCookieJar) {
        jar = cookieJar
        client = OkHttpClient.Builder()
            .cookieJar(jar)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /** Opens a URL with the session cookies. 401/403 pages are returned (they carry useful HTML). */
    fun open(url: String, form: Map<String, String>? = null, referer: String = ""): Response {
        val b = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "es-ES,es;q=0.8,en;q=0.6")
        if (referer.isNotEmpty()) b.header("Referer", referer)
        if (form != null) {
            val fb = FormBody.Builder()
            form.forEach { (k, v) -> fb.add(k, v) }
            b.post(fb.build())
        }
        val resp = client.newCall(b.build()).execute()
        if (!resp.isSuccessful && resp.code != 401 && resp.code != 403) {
            val code = resp.code
            resp.close()
            throw IOException("HTTP $code en $url")
        }
        return resp
    }

    /** (body, finalUrl) */
    fun text(url: String, form: Map<String, String>? = null, referer: String = ""): Pair<String, String> =
        open(url, form, referer).use { (it.body?.string() ?: "") to it.request.url.toString() }
}

interface SessionCookieJar : CookieJar {
    fun clear(domain: String)
}

/** Cookies kept only in memory (tests). */
class MemoryCookieJar : SessionCookieJar {
    private val cookies = mutableListOf<Cookie>()

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        for (c in cookies) {
            this.cookies.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
            this.cookies.add(c)
        }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> = cookies.filter { it.matches(url) }

    @Synchronized
    override fun clear(domain: String) {
        cookies.removeAll { it.domain.trimStart('.').endsWith(domain) }
    }
}

/** Cookie jar saved in private SharedPreferences (session cookies included, like the Deck app). */
class PersistentCookieJar(ctx: Context) : SessionCookieJar {
    private val prefs = ctx.getSharedPreferences("cookies", Context.MODE_PRIVATE)
    private val cookies = mutableListOf<Cookie>()

    init {
        runCatching {
            val arr = JSONArray(prefs.getString("all", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val b = Cookie.Builder()
                    .name(o.getString("name"))
                    .value(o.getString("value"))
                    .path(o.optString("path", "/"))
                    .expiresAt(o.optLong("expiresAt"))
                val domain = o.getString("domain")
                if (o.optBoolean("hostOnly")) b.hostOnlyDomain(domain) else b.domain(domain)
                if (o.optBoolean("secure")) b.secure()
                if (o.optBoolean("httpOnly")) b.httpOnly()
                cookies.add(b.build())
            }
        }
    }

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val now = System.currentTimeMillis()
        for (c in cookies) {
            this.cookies.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
            if (c.expiresAt > now) this.cookies.add(c)
        }
        persist()
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        cookies.removeAll { it.expiresAt <= now }
        return cookies.filter { it.matches(url) }
    }

    @Synchronized
    override fun clear(domain: String) {
        cookies.removeAll { it.domain.trimStart('.').endsWith(domain) }
        persist()
    }

    private fun persist() {
        val arr = JSONArray()
        for (c in cookies) {
            arr.put(
                JSONObject()
                    .put("name", c.name).put("value", c.value)
                    .put("domain", c.domain).put("path", c.path)
                    .put("expiresAt", c.expiresAt)
                    .put("hostOnly", c.hostOnly).put("secure", c.secure).put("httpOnly", c.httpOnly)
            )
        }
        prefs.edit().putString("all", arr.toString()).apply()
    }
}
