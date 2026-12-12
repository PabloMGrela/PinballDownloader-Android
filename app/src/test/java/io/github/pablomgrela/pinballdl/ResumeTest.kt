package io.github.pablomgrela.pinballdl

import io.github.pablomgrela.pinballdl.net.Reporter
import io.github.pablomgrela.pinballdl.net.Sites
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import kotlin.random.Random

/** A download that loses the connection halfway must resume with Range and end byte-identical. */
class ResumeTest {
    private val data = Random(42).nextBytes(3 * 1024 * 1024)
    private val out = File("build/resume-test").apply { deleteRecursively(); mkdirs() }

    private fun cutResponse() = MockResponse()
        .setHeader("Content-Type", "application/zip")
        .setHeader("Content-Disposition", "attachment; filename=\"table.vpx\"")
        .setBody(Buffer().write(data))
        .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)

    @Test
    fun resumesWithRange() {
        MockWebServer().use { server ->
            server.enqueue(cutResponse())
            server.start()
            // Second request: answer the Range from wherever the client got to.
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                var first = true
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    if (first) { first = false; return cutResponse() }
                    val from = request.getHeader("Range")!!.removePrefix("bytes=").removeSuffix("-").toInt()
                    return MockResponse().setResponseCode(206)
                        .setHeader("Content-Type", "application/zip")
                        .setHeader("Content-Range", "bytes $from-${data.size - 1}/${data.size}")
                        .setBody(Buffer().write(data, from, data.size - from))
                }
            }
            val logs = mutableListOf<String>()
            val f = Sites.downloadDirect(server.url("/table.vpx").toString(), out, Reporter(log = { logs += it; println("  $it") })) { _, _ -> }
            assertEquals("table.vpx", f.name)
            assertEquals(data.size.toLong(), f.length())
            assertArrayEquals(data, f.readBytes())
            val second = run { server.takeRequest(); server.takeRequest() }
            println("RESUME second request Range=${second.getHeader("Range")}")
            assert(logs.any { "Reanudando" in it })
        }
    }

    @Test
    fun restartsWhenRangeIgnored() {
        MockWebServer().use { server ->
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                var first = true
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    if (first) { first = false; return cutResponse() }
                    return MockResponse().setHeader("Content-Type", "application/zip").setBody(Buffer().write(data))
                }
            }
            server.start()
            val f = Sites.downloadDirect(server.url("/t.vpx").toString(), out, Reporter()) { _, _ -> }
            assertArrayEquals(data, f.readBytes())
        }
    }
}
