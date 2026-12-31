package tv.own.owntv.core.timeshift

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.own.owntv.core.timeshift.TsCutterTest.Companion.PMT_PID
import tv.own.owntv.core.timeshift.TsCutterTest.Companion.VIDEO_PID
import tv.own.owntv.core.timeshift.TsCutterTest.Companion.packet
import tv.own.owntv.core.timeshift.TsCutterTest.Companion.patPayload
import tv.own.owntv.core.timeshift.TsCutterTest.Companion.pmtPayload
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** A rewind goes back as far as it was asked to, also when the channel was away for a while in between. */
class TimeshiftHoleTest {

    private val dir: File = Files.createTempDirectory("timeshift-hole").toFile()
    private val now = AtomicLong(START)
    private val session = TimeshiftSession("tok", "ch", File(dir, "s"), clock = { now.get() })

    @After
    fun cleanUp() {
        session.close()
        runCatching { dir.deleteRecursively() }
    }

    /** [seconds] of TS with a keyframe every two seconds, its clock starting at [startMs]. */
    private fun segment(startMs: Long, seconds: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(packet(pid = 0, pusi = true, payload = patPayload()))
        out.write(packet(pid = PMT_PID, pusi = true, payload = pmtPayload()))
        for (i in 0 until seconds * 2) {
            out.write(packet(pid = VIDEO_PID, pusi = true, rai = i % 4 == 0, pcrMs = startMs + i * 500L))
        }
        return out.toByteArray()
    }

    private fun list(first: Int, vararg names: String) =
        "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:$first\n" +
            names.joinToString("") { "#EXTINF:1,\n$it\n" }

    /** Six seconds saved, a minute of nothing, then the encoder counts from [restartAt] again. */
    private fun saveAcrossReset(restartAt: Int, before: Int) {
        val polls = AtomicInteger()
        val old = list(before, "old0", "old1", "old2")
        val new = list(restartAt, "new0", "new1", "new2")
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath.trimStart('/')
            val body = when {
                path == "live.m3u8" -> when (polls.getAndIncrement()) {
                    0 -> old
                    1 -> { now.set(START + 67_000); new }
                    else -> new
                }.toByteArray()
                path.startsWith("old") -> segment(500_000L + path.last().digitToInt() * 2_000L, 2)
                else -> segment(path.last().digitToInt() * 18_000L, 18)
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("")
                .body(body.toResponseBody()).build()
        }.build()
        val downloader = TimeshiftDownloader(
            client = client,
            session = session,
            request = TimeshiftDownloader.Target({ "http://provider.test/live.m3u8" }, "test", emptyMap(), null),
            windowMs = { 600_000L },
            clock = { now.get() },
        )
        runBlocking { withTimeoutOrNull(3_500) { downloader.run() } }
        assertTrue("the playlist was asked for again", polls.get() >= 3)
    }

    private fun rewindBySixtySeconds() {
        now.set(START + 67_000 + 54_000) // as long as the new pictures last
        val edge = session.playableEdgeWallMs()!!
        session.open(session.pieceAt(edge - 60_000)).use {
            val behind = edge - session.readingFromWallMs!!
            assertTrue("a rewind of 60 s showed ${behind / 1000} s behind live", behind in 50_000..62_000)
        }
    }

    @Test
    fun `a rewind of a minute stays one after the numbers started again a little lower`() {
        saveAcrossReset(restartAt = 1, before = 3)
        rewindBySixtySeconds()
    }

    @Test
    fun `a rewind of a minute stays one after the numbers started again far below`() {
        saveAcrossReset(restartAt = 1, before = 5_000)
        rewindBySixtySeconds()
    }

    @Test
    fun `a rewind of a minute stays one after the numbers started again at zero`() {
        saveAcrossReset(restartAt = 0, before = 5_000)
        rewindBySixtySeconds()
    }

    private fun piece(durationMs: Long) {
        session.beginPiece()
        session.write(byteArrayOf(1), 0, 1)
        session.flush()
        now.addAndGet(durationMs)
        session.endPiece(durationMs)
    }

    @Test
    fun `aiming into a hole lands behind it, and a step back from there gets across`() {
        repeat(3) { piece(2_000) }
        session.markGap()
        now.addAndGet(60_000)
        repeat(3) { piece(2_000) }
        val afterHole = session.gaps().single().last + 1
        assertEquals(3L, session.pieceAt(afterHole - 10_000))
        assertEquals(3L, session.pieceAt(afterHole - 10_000, watchingWallMs = afterHole + 5_000))
        assertEquals(2L, session.pieceAt(afterHole - 10_000, watchingWallMs = afterHole + 1_000))
        assertEquals("a step forward lands behind the hole too", 3L, session.pieceAt(START + 7_000, watchingWallMs = START + 5_000))
    }

    @Test
    fun `a piece cut short by a dead connection lasts as long as its bytes came`() {
        session.beginPiece()
        now.addAndGet(1_000)
        session.write(byteArrayOf(1), 0, 1)
        session.flush()
        now.addAndGet(20_000) // the socket stays silent until it times out
        session.endPiece(durationMs = null)
        assertEquals(START + 1_000, session.liveEdgeWallMs())
    }

    private companion object {
        const val START = 1_000_000L
    }
}
