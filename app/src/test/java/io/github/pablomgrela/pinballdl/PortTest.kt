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

    /** Script forms the old line-start regex missed. */
    @Test
    fun romNameForms() {
        val dir = File(out, "forms").apply { mkdirs() }
        fun detect(script: String): RomDetect.Info {
            val f = File(dir, "t.vpx")
            f.writeText("\u0000\u0001junk\n" + script + "\n\u0000")
            return RomDetect.analyze(f)
        }
        assertEquals("mm_109c", detect("LoadVPM \"01560000\", \"WPC.VBS\", 3.26\nDim cGameName : cGameName = \"mm_109c\"").rom)
        val sel = detect("Select Case RomSet\n  Case 1: cGameName = \"taf_l7\"\n  Case 2: cGameName = \"taf_h4\"\nEnd Select\nLoadVPM \"x\",\"s11.vbs\",1")
        assertEquals("taf_l7", sel.rom)
        assertEquals(listOf("taf_h4"), sel.alternatives)
        assertEquals("ij_l7", detect("With Controller\n  .GameName = \"ij_l7\" ' main\nEnd With\nLoadVPM \"x\",\"y\",1").rom)
        val com = detect("Const cGameName = \"mm_109b\" ' or \"x\"\n'Const cGameName = \"mm_10\"\nLoadVPM \"x\",\"y\",1")
        assertEquals("mm_109b", com.rom)
        assertEquals(listOf("mm_10"), com.alternatives)
        assertEquals("", detect("LoadVPM \"x\",\"y\",1\ncGameName = RomSets(1)\nRomSets = Array(\"afm_113b\", \"afm_113\")").rom)
        val f = File(dir, "t.vpx")
        assertEquals("afm_113b", RomDetect.findQuoted(f, listOf("afm_11", "afm_113", "afm_113b")))
        // "highscoreGameName = ..." must not count
        assertEquals("", detect("LoadVPM \"x\",\"y\",1\nHighScoreGameName = \"nope\"").rom)
    }

    @Test
    fun backglassChoice() {
        val d = File(out, "b2s").apply { deleteRecursively(); mkdirs() }
        val names = listOf(
            "Theatre of Magic (Bally 1995) b2s 2 screen flashy.directb2s",
            "Theatre of Magic (Bally 1995) b2s FullDMD flashy.directb2s",
            "Theatre of Magic (Bally 1995) b2s FullDMD.directb2s",
        )
        names.forEach { File(d, it).writeText("x") }
        File(d, "Theatre of magic (Bally 1995)_Bigus(MOD)4.0.vpx").writeText("x")
        io.github.pablomgrela.pinballdl.dl.Installer.renameB2s(d)
        val left = d.list()!!.filter { it.endsWith(".directb2s") }.sorted()
        assertEquals(
            listOf(
                "Theatre of Magic (Bally 1995) b2s 2 screen flashy.directb2s",
                "Theatre of Magic (Bally 1995) b2s FullDMD flashy.directb2s",
                "Theatre of magic (Bally 1995)_Bigus(MOD)4.0.directb2s",
            ),
            left,
        )
    }

    /** Analyze one table: PINBALL_VPX=/path/to/table.vpx */
    @Test
    fun analyzeOne() {
        val path = System.getenv("PINBALL_VPX") ?: ""
        assumeTrue(path.isNotEmpty())
        val i = RomDetect.analyze(File(path))
        println("ONE uses=${i.usesPinmame} rom=${i.rom} alts=${i.alternatives}")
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
            if (site == "VPUniverse") continue // 25 downloads/day per account: don't spend them in tests
            // A small ROM hosted on this site
            val link = rs.flatMap { it.validRomLinks }.firstOrNull { it.site == site && it.label.isNotEmpty() }
                ?: continue
            val dest = File(out, "dl_$site").apply { deleteRecursively() }
            val files = Sites.download(link.url, dest, rep) { _, _ -> }
            for (f in files) println("LIVE $site ${link.label}: ${f.name} ${f.length()} bytes ${Archives.classify(f)}")
        }
        // VPForums ROM index: full build, then a ROM that VPSdb doesn't know
        if (creds.has("VPForums")) {
            val dir = File(out, "romindex").apply { mkdirs() }
            val t0 = System.currentTimeMillis()
            io.github.pablomgrela.pinballdl.catalog.RomIndex.ensure(dir, rep)
            val st = io.github.pablomgrela.pinballdl.catalog.RomIndex.state.value
            println("LIVE index ${st.count} ROMs in ${(System.currentTimeMillis() - t0) / 1000}s")
            val vps = rs.flatMap { it.validRomLinks }.map { it.label.lowercase() }.toSet()
            val extra = listOf("taf_l5", "agent777", "memlane", "zankor").firstOrNull {
                it !in vps && io.github.pablomgrela.pinballdl.catalog.RomIndex.find(it) != null
            }
            println("LIVE index search 'addams': " + io.github.pablomgrela.pinballdl.catalog.RomIndex.search("addams").take(3))
            if (extra != null) {
                val e = io.github.pablomgrela.pinballdl.catalog.RomIndex.find(extra)!!
                val got = Sites.download(e.url, File(out, "dl_index").apply { deleteRecursively() }, rep) { _, _ -> }
                println("LIVE index ROM not in VPSdb: $extra -> " + got.map { "${it.name} ${Archives.classify(it)}" })
            }
        }
    }
}
