package io.github.pablomgrela.pinballdl

import io.github.pablomgrela.pinballdl.catalog.Catalog
import io.github.pablomgrela.pinballdl.catalog.Filters
import io.github.pablomgrela.pinballdl.dl.Archives
import io.github.pablomgrela.pinballdl.dl.Kind
import io.github.pablomgrela.pinballdl.dl.RomDetect
import io.github.pablomgrela.pinballdl.net.Credentials
import io.github.pablomgrela.pinballdl.net.Http
import io.github.pablomgrela.pinballdl.net.MemoryCookieJar
import io.github.pablomgrela.pinballdl.net.Reporter
import io.github.pablomgrela.pinballdl.net.Sites
import io.github.pablomgrela.pinballdl.net.filenameFor
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Checks the Kotlin port against the Deck app's data. These read files on the build machine
 * (Pinball Manager cache and tables) and are skipped when those are missing.
 */
class PortTest {
    private val home = File(System.getProperty("pinball.home") ?: System.getProperty("user.home"))
    private val pm = File(home, "Applications/PinballManager")
    private val out = File("build/port-test").apply { mkdirs() }

    @Test
    fun filenames() {
        assertEquals("Table.vpx", filenameFor("https://x/a", "attachment; filename=\"Table.vpx\""))
        assertEquals("ij_l7.zip", filenameFor("https://x/ij_l7.zip.0123456789abcdef0123456789abcdef", null))
        assertEquals("splitsec.zip", filenameFor("https://x/index.php", "attachment; filename*=iso-8859-1''splitsec.zip"))
        assertEquals("A B+C.zip", filenameFor("https://x/a", "attachment; filename*=UTF-8''A%20B+C.zip"))
    }

    @Test
    fun catalog() {
        val f = File(pm, "cache/vpsdb.json")
        assumeTrue(f.isFile)
        val rs = Catalog.parse(f.readText())
        val all = Catalog.search(rs, Filters(onlyFetchable = false), limit = 100000).second
        val fetchable = Catalog.search(rs, Filters(), limit = 100000).second
        val vpu = Catalog.search(rs, Filters(onlyFetchable = false, site = "VPUniverse"), limit = 100000).second
        val godz = Catalog.search(rs, Filters(onlyFetchable = false, query = "godzilla"), limit = 100000).second
        val noRom = Catalog.search(rs, Filters(onlyFetchable = false, noRom = true), limit = 100000).second
        val roms = Catalog.findRomLinks(rs, "ij_l7").size
        File(out, "catalog.txt").writeText("releases=${rs.size} vpx=$all vpu=$vpu godzilla=$godz norom=$noRom ij_l7=$roms\n")
        println("KOTLIN catalog releases=${rs.size} vpx=$all fetchable=$fetchable vpu=$vpu godzilla=$godz norom=$noRom ij_l7=$roms")
    }

    @Test
    fun romDetection() {
        val tables = File(home, "Games/VPinballX/Tables")
        assumeTrue(tables.isDirectory)
        val lines = tables.walkTopDown().filter { it.isFile && it.extension.equals("vpx", true) }
            .sortedBy { it.path }.map { v ->
                val t0 = System.currentTimeMillis()
                val i = RomDetect.analyze(v)
                println("  ${System.currentTimeMillis() - t0} ms  ${v.name}")
                "${v.relativeTo(tables).path}|${i.usesPinmame}|${i.rom}|${i.alternatives.joinToString(",")}"
            }.toList()
        File(out, "roms.txt").writeText(lines.joinToString("\n") + "\n")
    }

    @Test
    fun archives() {
        val roms = File(home, "Games/VPinballX/Tables").walkTopDown()
            .filter { it.isFile && it.path.contains("pinmame/roms/") && it.extension == "zip" }.toList()
        assumeTrue(roms.isNotEmpty())
        for (z in roms) println("  ${Archives.classify(z)}  ${z.name}")
        assertEquals(Kind.ROM_ZIP, Archives.classify(roms.first()))
    }

    /** Real login + ROM download with the Deck app's saved accounts. Run with PINBALL_LIVE=1. */
    @Test
    fun liveSites() {
        assumeTrue(System.getenv("PINBALL_LIVE") == "1")
        val credFile = File(pm, "credentials.json")
        assumeTrue(credFile.isFile)
        val creds = JSONObject(credFile.readText())
        Credentials.source = { site ->
            creds.optJSONObject(site)?.let { Credentials.Cred(it.getString("user"), it.getString("password")) }
        }
        Http.init(MemoryCookieJar())
        val rs = Catalog.parse(File(pm, "cache/vpsdb.json").readText())
        val rep = Reporter(log = { println("    $it") })
        for (site in Sites.SUPPORTED) {
            if (!creds.has(site)) continue
            val c = Sites.forSite(site)!!
            c.login(rep)
            println("LIVE $site session=${c.checkSession()}")
            // A small ROM hosted on this site
            val link = rs.flatMap { it.validRomLinks }.firstOrNull { it.site == site && it.label.isNotEmpty() }
                ?: continue
            val dest = File(out, "dl_$site").apply { deleteRecursively() }
            val files = Sites.download(link.url, dest, rep) { _, _ -> }
            for (f in files) println("LIVE $site ${link.label}: ${f.name} ${f.length()} bytes ${Archives.classify(f)}")
        }
    }
}
