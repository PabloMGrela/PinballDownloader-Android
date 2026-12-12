package io.github.pablomgrela.pinballdl.net

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.net.URLDecoder

/*
 * Logged-in downloads from VPUniverse (Invision Community 4) and VPForums (IP.Board 3).
 * Port of pinball_sites.py from Pinball Manager (Steam Deck).
 */

open class SiteError(msg: String) : Exception(msg)
class MissingCredentials(val site: String) : SiteError("Faltan el usuario y la contraseña de $site.")
class LoginFailed(msg: String) : SiteError(msg)

private const val MAX_STEPS = 15
private const val MAX_WAIT_SECONDS = 120

// ---------------------------------------------------------------------------
// HTML helpers
// ---------------------------------------------------------------------------

private val ENTITY_RE = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos);")

internal fun unescapeHtml(s: String): String {
    if ('&' !in s) return s
    return ENTITY_RE.replace(s) { m ->
        val e = m.groupValues[1]
        when {
            e == "amp" -> "&"
            e == "lt" -> "<"
            e == "gt" -> ">"
            e == "quot" -> "\""
            e == "apos" -> "'"
            e.startsWith("#x") -> e.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value
            else -> e.substring(1).toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value
        }
    }
}

private val HREF_RE = Regex("""href\s*=\s*(["'])(.*?)\1""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

internal fun hrefs(page: String): List<String> =
    HREF_RE.findAll(page).map { unescapeHtml(it.groupValues[2]).trim() }.toList()

internal fun formValue(page: String, name: String): String {
    val re = Regex(
        """<input[^>]*name\s*=\s*["']${Regex.escape(name)}["'][^>]*value\s*=\s*["']([^"']*)["']""",
        RegexOption.IGNORE_CASE,
    )
    return re.find(page)?.let { unescapeHtml(it.groupValues[1]) } ?: ""
}

internal fun errorText(page: String): String {
    // <noscript> carries a generic "Javascript Disabled" error on every IP.Board page.
    // VPUniverse daily quota: "You may only download 25 files per day. You will be able to ... after 12/12/26 11:46 PM."
    Regex("""You may only download (\d+) files per day\.(?:\s*You will be able to download this file after ([^<.]+?)\.)?""")
        .find(page)?.let { m ->
            val wh = m.groupValues[2].trim()
            return "Has llegado al límite de ${m.groupValues[1]} descargas al día" + if (wh.isNotEmpty()) " (podrás volver a partir de $wh)." else "."
        }
    val p = Regex("<noscript>.*?</noscript>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).replace(page, " ")
    val pats = listOf(
        """class=["'][^"']*ipsMessage_error[^"']*["'][^>]*>(.*?)</""",
        """class=["'][^"']*message error[^"']*["'][^>]*>(.*?)</""",
        """<p class=["']ipsType_reset ipsType_large["'][^>]*>(.*?)</p>""",
    )
    for (pat in pats) {
        val m = Regex(pat, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(p) ?: continue
        val txt = unescapeHtml(m.groupValues[1].replace(Regex("<[^>]+>"), " ")).replace(Regex("\\s+"), " ").trim()
        if (txt.isNotEmpty()) return txt.take(300)
    }
    return ""
}

/** "...&hash=x#-33" and "...&hash=x#{url}" are the same page. */
internal fun noFragment(u: String): String = u.substringBefore('#')

internal fun join(base: String, u: String): String = base.toHttpUrlOrNull()?.resolve(u)?.toString() ?: u

/** Non-empty query values (like Python's parse_qs, which drops blanks). */
internal fun param(u: String, name: String): List<String> =
    u.toHttpUrlOrNull()?.queryParameterValues(name)?.filterNotNull()?.filter { it.isNotEmpty() } ?: emptyList()

private fun isHtml(resp: Response): Boolean {
    val ct = (resp.header("Content-Type") ?: "").lowercase()
    return "text/html" in ct || "application/xhtml" in ct || "application/json" in ct
}

private fun waitSeconds(page: String): Int {
    val s = page.trim()
    if (s.startsWith("{")) {
        runCatching {
            val d = JSONObject(s).opt("download")?.toString() ?: ""
            if (d.isNotEmpty() && d.all { it.isDigit() }) return d.toInt()
        }
    }
    val pats = listOf(
        """data-(?:ips)?(?:download)?wait\s*=\s*["'](\d+)["']""",
        """data-role=["']downloadCounter["'][^>]*>\s*(\d+)""",
        """data-secondsleft=["'](\d+)["']""",
    )
    for (pat in pats) {
        val m = Regex(pat, RegexOption.IGNORE_CASE).find(page) ?: continue
        val n = m.groupValues[1].toIntOrNull() ?: continue
        if (n in 1..600) return n
    }
    return 0
}

private fun urlDecode(s: String, charset: String = "UTF-8"): String =
    runCatching { URLDecoder.decode(s.replace("+", "%2B"), charset) }.getOrDefault(s)

internal fun filenameFor(url: String, contentDisposition: String?): String {
    val cd = contentDisposition ?: ""
    // RFC 5987: filename*=<charset>''<pct-encoded> (VPForums sends iso-8859-1)
    val ext = Regex("""filename\*\s*=\s*([A-Za-z0-9_\-]+)'[^']*'([^;\r\n]+)""").find(cd)
    var name = if (ext != null) {
        urlDecode(ext.groupValues[2].trim().trim('"'), ext.groupValues[1])
    } else {
        Regex("""filename\s*=\s*"?([^";\r\n]+)"?""", RegexOption.IGNORE_CASE).find(cd)
            ?.let { urlDecode(it.groupValues[1].trim()) } ?: ""
    }
    if (name.isEmpty()) {
        name = urlDecode(url.toHttpUrlOrNull()?.encodedPath?.substringAfterLast('/') ?: "")
    }
    // IPS stores files as "name.ext.<hash>": strip the storage hash.
    name = name.replace(Regex("""\.([A-Za-z0-9]{2,9})\.[0-9a-f]{32}$"""), ".$1")
    name = name.substringAfterLast('/').replace("\\", "_").trim()
    return name.ifEmpty { "descarga.bin" }
}

private fun uniqueFile(dir: File, name: String): File {
    var out = File(dir, name)
    var n = 1
    val stem = name.substringBeforeLast('.', name)
    val ext = if ('.' in name) "." + name.substringAfterLast('.') else ""
    while (out.exists()) {
        out = File(dir, "$stem ($n)$ext")
        n++
    }
    return out
}

private const val RESUME_ATTEMPTS = 8

/**
 * Streams a file response to disk. If the connection drops (screen off, Wi-Fi sleeping or
 * switching networks...), waits and resumes from the last byte with an HTTP Range request
 * to the same final URL; if the server ignores Range, it starts that file again.
 */
private fun streamToFile(
    resp: Response, url: String, destDir: File, rep: Reporter, progress: Progress,
    client: okhttp3.OkHttpClient = Http.client, userAgent: String = Http.USER_AGENT,
): File {
    val finalUrl = resp.request.url.toString()
    val name = filenameFor(finalUrl, resp.header("Content-Disposition"))
    val out = uniqueFile(destDir, name)
    val tmp = File(destDir, ".${out.name}.part")
    var total = resp.body?.contentLength()?.coerceAtLeast(0) ?: 0L
    rep.log("Descargando $name" + (if (total > 0) " (%.1f MB)".format(total / 1048576.0) else "") + "...")
    var done = 0L
    var current: Response? = resp
    var attempt = 0
    try {
        java.io.FileOutputStream(tmp).use { fh ->
            val buf = ByteArray(262144)
            while (true) {
                try {
                    val body = current?.body ?: throw java.io.IOException("respuesta vacía")
                    body.byteStream().use { input ->
                        while (true) {
                            rep.check()
                            val n = input.read(buf)
                            if (n < 0) break
                            fh.write(buf, 0, n)
                            done += n
                            progress(done, total)
                        }
                    }
                    if (total > 0 && done < total) throw java.io.IOException("conexión cerrada antes de tiempo")
                    break
                } catch (e: java.io.IOException) {
                    current?.close()
                    current = null
                    attempt++
                    if (attempt > RESUME_ATTEMPTS) {
                        throw SiteError("La descarga de $name se cortó y no se pudo reanudar (${e.message}).")
                    }
                    val wait = minOf(60, 3 * attempt * attempt)
                    rep.log("Conexión perdida (${e.message}); reanudo en $wait s…")
                    rep.sleep(wait)
                    val req = okhttp3.Request.Builder().url(finalUrl)
                        .header("User-Agent", userAgent)
                        .apply { if (done > 0) header("Range", "bytes=$done-") }
                        .build()
                    val r = runCatching { client.newCall(req).execute() }.getOrNull() ?: continue
                    when {
                        r.code == 206 -> {
                            rep.log("Reanudando $name desde %.1f MB".format(done / 1048576.0))
                            current = r
                        }
                        r.isSuccessful && !isHtml(r) -> {
                            // Server ignored Range: start this file again.
                            fh.channel.truncate(0)
                            fh.channel.position(0)
                            done = 0
                            total = r.body?.contentLength()?.coerceAtLeast(0) ?: total
                            current = r
                        }
                        else -> r.close() // e.g. 503 while the network settles: try again
                    }
                }
            }
        }
        if (!tmp.renameTo(out)) throw SiteError("No se pudo guardar ${out.name}")
    } finally {
        current?.close()
        if (tmp.exists()) tmp.delete()
    }
    rep.log("Descargado ${out.name} (%.1f MB)".format(done / 1048576.0))
    return out
}

// ---------------------------------------------------------------------------
// Site clients
// ---------------------------------------------------------------------------

abstract class SiteClient {
    abstract val name: String
    abstract val domain: String

    abstract fun loggedIn(page: String): Boolean
    abstract fun showsLoginForm(page: String): Boolean
    protected abstract fun doLogin(user: String, password: String)
    abstract fun firstDownloadLinks(page: String, pageUrl: String): List<String>
    abstract fun nextDownloadLinks(page: String, url: String): List<String>
    open fun testUrl(): String = "https://$domain/"

    fun handles(url: String): Boolean =
        url.toHttpUrlOrNull()?.host?.lowercase()?.endsWith(domain) == true

    fun login(rep: Reporter = Reporter()) {
        val c = Credentials.get(name) ?: throw MissingCredentials(name)
        rep.log("Iniciando sesión en $name como ${c.user}...")
        Http.jar.clear(domain)
        doLogin(c.user, c.password)
        rep.log("Sesión iniciada en $name.")
    }

    fun checkSession(): Boolean = loggedIn(Http.text(testUrl()).first)

    fun getPage(url: String, rep: Reporter): Pair<String, String> {
        var r = Http.text(url)
        if (!loggedIn(r.first)) {
            login(rep)
            r = Http.text(url)
            if (!loggedIn(r.first)) throw LoginFailed("$name: la sesión no se mantiene tras iniciar sesión.")
        }
        return r
    }

    /** Download every file offered on a site's file page into destDir. */
    fun download(pageUrl: String, destDir: File, rep: Reporter, progress: Progress): List<File> {
        destDir.mkdirs()
        val (page, final) = getPage(pageUrl, rep)
        var queue = firstDownloadLinks(page, final).map(::noFragment).distinct().toMutableList()
        if (queue.isEmpty()) {
            val err = errorText(page)
            throw SiteError(
                "No encuentro el botón de descarga en $name." +
                    if (err.isNotEmpty()) " La web dice: $err" else " ¿Quizá el archivo fue retirado o tu cuenta no tiene permiso?"
            )
        }
        val seen = mutableSetOf<String>()
        val files = mutableListOf<File>()
        var relogged = false
        var steps = 0
        var referer = final
        while (queue.isNotEmpty() && steps < MAX_STEPS) {
            rep.check()
            val url = queue.removeAt(0)
            if (!seen.add(url)) continue
            steps++
            if (System.getenv("PINBALL_TRACE") == "1") println("TRACE step $steps: $url")
            val resp = Http.open(url, referer = referer)
            if (!isHtml(resp)) {
                files += streamToFile(resp, url, destDir, rep, progress)
                continue
            }
            val body = resp.use { it.body?.string() ?: "" }

            val wait = waitSeconds(body)
            if (wait > 0) {
                val w = minOf(wait, MAX_WAIT_SECONDS)
                rep.log("$name pide esperar $w s antes de descargar...")
                rep.sleep(w + 1)
                seen.remove(url)
                queue.add(0, url)
                continue
            }

            if (showsLoginForm(body) && !loggedIn(body)) {
                if (relogged) throw LoginFailed("$name sigue pidiendo iniciar sesión.")
                relogged = true
                login(rep)
                seen.remove(url)
                queue.add(0, url)
                continue
            }

            // Once a file arrived, other pages are just the same download again.
            if (files.isNotEmpty()) continue
            val nxt = nextDownloadLinks(body, url).map(::noFragment).distinct().filter { it !in seen && it !in queue }
            if (nxt.isEmpty() && files.isEmpty()) {
                val err = errorText(body)
                throw SiteError("$name no entregó el archivo." + if (err.isNotEmpty()) " La web dice: $err" else "")
            }
            queue = (nxt + queue).toMutableList()
            referer = url
        }
        if (files.isEmpty()) throw SiteError("$name: no se descargó ningún archivo.")
        return files
    }
}

class VPUniverse : SiteClient() {
    override val name = "VPUniverse"
    override val domain = "vpuniverse.com"

    override fun loggedIn(page: String) =
        "do=logout" in page || "id=\"elUserLink\"" in page || "id='elUserLink'" in page

    override fun showsLoginForm(page: String) = "_processLogin" in page

    override fun doLogin(user: String, password: String) {
        val loginUrl = "https://vpuniverse.com/login/"
        val (form, _) = Http.text(loginUrl)
        val csrf = formValue(form, "csrfKey")
        if (csrf.isEmpty()) throw LoginFailed("VPUniverse: no se pudo leer el formulario de login (¿Cloudflare?).")
        val (page, _) = Http.text(
            loginUrl,
            mapOf(
                "csrfKey" to csrf,
                "auth" to user,
                "password" to password,
                "remember_me" to "1",
                "_processLogin" to "usernamepassword",
            ),
            referer = loginUrl,
        )
        if (loggedIn(page)) return
        val low = page.lowercase()
        if ("mfa" in low && ("verification" in low || "two" in low || "authenticat" in low)) {
            throw LoginFailed("VPUniverse pide verificación en dos pasos (2FA): desactívala o descarga en el navegador.")
        }
        val err = errorText(page)
        throw LoginFailed("VPUniverse rechazó el login." + if (err.isNotEmpty()) " $err" else " Revisa usuario y contraseña.")
    }

    private fun isDl(u: String): Boolean =
        "/files/file/" in u && param(u, "do") == listOf("download") && param(u, "version").isEmpty()

    override fun firstDownloadLinks(page: String, pageUrl: String): List<String> {
        val out = mutableListOf<String>()
        for (h in hrefs(page)) {
            val u = join(pageUrl, h)
            if (isDl(u) && u !in out) out.add(u)
        }
        // The plain "?do=download&csrfKey=" button first; specific r= links after.
        return out.sortedWith(compareBy({ "r=" in it }, { "confirm=" in it })).take(1)
    }

    override fun nextDownloadLinks(page: String, url: String): List<String> {
        val s = page.trim()
        if (s.startsWith("{")) {
            runCatching {
                val r = JSONObject(s).opt("redirect")
                if (r is String) return listOf(r)
            }
        }
        val out = mutableListOf<String>()
        for (h in hrefs(page)) {
            val u = join(url, h)
            if (!isDl(u) || u in out) continue
            if (param(u, "r").isNotEmpty() || param(u, "confirm").isNotEmpty()) out.add(u)
        }
        return out
    }
}

class VPForums : SiteClient() {
    override val name = "VPForums"
    override val domain = "vpforums.org"

    override fun testUrl() = "https://www.vpforums.org/index.php"

    override fun loggedIn(page: String) = "do=logout" in page || "do=logout" in page.replace("&amp;", "&")

    override fun showsLoginForm(page: String) = "ips_password" in page

    override fun doLogin(user: String, password: String) {
        val loginUrl = "https://www.vpforums.org/index.php?app=core&module=global&section=login"
        val (form, _) = Http.text(loginUrl)
        val authKey = formValue(form, "auth_key")
        val action = Regex("""<form[^>]*action=["']([^"']*section=login[^"']*do=process[^"']*)["']""")
            .find(form)?.let { unescapeHtml(it.groupValues[1]) } ?: ""
        if (authKey.isEmpty() || action.isEmpty()) {
            throw LoginFailed("VPForums: no se pudo leer el formulario de login (¿Cloudflare?).")
        }
        val (page, _) = Http.text(
            join(loginUrl, action),
            mapOf(
                "auth_key" to authKey,
                "referer" to "https://www.vpforums.org/index.php",
                "ips_username" to user,
                "ips_password" to password,
                "rememberMe" to "1",
            ),
            referer = loginUrl,
        )
        if (loggedIn(page) || checkSession()) return
        val err = errorText(page)
        val hint = if ("@" in user) " VPForums pide el NOMBRE DE USUARIO (el que se ve en el foro), no el email." else ""
        throw LoginFailed("VPForums rechazó el login." + (if (err.isNotEmpty()) " $err" else " Revisa usuario y contraseña.") + hint)
    }

    override fun firstDownloadLinks(page: String, pageUrl: String): List<String> {
        val out = mutableListOf<String>()
        for (h in hrefs(page)) {
            val u = join(pageUrl, h)
            if (param(u, "app") == listOf("downloads") && param(u, "section") == listOf("download") &&
                param(u, "do") == listOf("confirm_download") && u !in out
            ) out.add(u)
        }
        return out.take(1)
    }

    override fun nextDownloadLinks(page: String, url: String): List<String> {
        val out = mutableListOf<String>()
        for (h in hrefs(page)) {
            val u = join(url, h)
            if (param(u, "app") != listOf("downloads") || param(u, "section") != listOf("download")) continue
            if (param(u, "do").firstOrNull() == "version_download") continue
            if (u !in out) out.add(u)
        }
        return out
    }
}

object Sites {
    val SUPPORTED = listOf("VPUniverse", "VPForums")
    private val clients: List<SiteClient> = listOf(VPUniverse(), VPForums())

    fun forSite(site: String): SiteClient? = clients.find { it.name == site }
    fun forUrl(url: String): SiteClient? = clients.find { it.handles(url) }

    fun download(url: String, dest: File, rep: Reporter, progress: Progress): List<File> {
        val c = forUrl(url) ?: throw SiteError("Web no soportada para descarga con sesión: $url")
        return c.download(url, dest, rep, progress)
    }

    /** Public direct file (GitHub, archive.org...). Rejects HTML login/bot pages. */
    fun downloadDirect(url: String, dest: File, rep: Reporter, progress: Progress): File {
        dest.mkdirs()
        rep.log("Descargando $url ...")
        val req = okhttp3.Request.Builder().url(url).header("User-Agent", Http.APP_AGENT).build()
        val resp = Http.plain.newCall(req).execute()
        if (!resp.isSuccessful) {
            val code = resp.code
            resp.close()
            throw SiteError("HTTP $code en $url")
        }
        val ct = (resp.header("Content-Type") ?: "").lowercase()
        if ("text/html" in ct || "application/xhtml" in ct) {
            resp.close()
            throw SiteError("Esta web devolvió una página HTML (requiere iniciar sesión o descarga manual en el navegador).")
        }
        val f = streamToFile(resp, url, dest, rep, progress, Http.plain, Http.APP_AGENT)
        val head = f.inputStream().use { s -> ByteArray(256).let { b -> String(b, 0, maxOf(0, s.read(b)), Charsets.ISO_8859_1) } }
            .trimStart().lowercase()
        if (head.startsWith("<!doctype html") || head.startsWith("<html") || head.startsWith("<head")) {
            f.delete()
            throw SiteError("El enlace devolvió HTML en lugar de un archivo descargable. Ábrelo en el navegador.")
        }
        return f
    }
}
