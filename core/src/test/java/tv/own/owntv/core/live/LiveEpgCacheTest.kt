package tv.own.owntv.core.live

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import tv.own.owntv.core.customize.CustomizeKeys
import tv.own.owntv.core.customize.SectionCustomizations
import tv.own.owntv.core.database.dao.EpgDao
import tv.own.owntv.core.database.dao.SourceDao
import tv.own.owntv.core.database.entity.ChannelEntity
import tv.own.owntv.core.database.entity.SourceEntity
import tv.own.owntv.core.epg.EpgSourceStore
import tv.own.owntv.core.model.SourceType
import tv.own.owntv.core.network.HttpClient
import tv.own.owntv.core.parser.XtEpgEntry
import tv.own.owntv.core.parser.XtreamClient
import tv.own.owntv.core.stalker.StalkerAuthManager
import tv.own.owntv.core.stalker.StalkerClient
import tv.own.owntv.core.stalker.StreamUrlResolver
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveEpgCacheTest {

    private val minute = 60_000L
    private val show = XtEpgEntry("News", null, startMs = 0, stopMs = 30 * minute)

    @Test
    fun `a fresh entry whose programme is still on air is used`() {
        assertTrue(cachedNowNextUsable(cachedAt = 28 * minute, data = EpgNowNext(show, null), now = 29 * minute))
    }

    @Test
    fun `an ended programme is not returned even while the cache is young`() {
        assertFalse(cachedNowNextUsable(cachedAt = 28 * minute, data = EpgNowNext(show, null), now = 30 * minute))
        assertFalse(cachedNowNextUsable(cachedAt = 28 * minute, data = EpgNowNext(show, null), now = 31 * minute))
    }

    @Test
    fun `an entry with nothing on air stays cached for its lifetime`() {
        assertTrue(cachedNowNextUsable(cachedAt = 0, data = EpgNowNext(null, show), now = 4 * minute))
    }

    @Test
    fun `an old entry is not used`() {
        assertFalse(cachedNowNextUsable(cachedAt = 0, data = EpgNowNext(show, null), now = 5 * minute))
    }

    @Test
    fun `a changed guide shift reaches the provider's cached rows once they are dropped`() = runBlocking {
        val listing = """{"epg_listings":[{"title":"TmV3cw==","start_timestamp":"1000","stop_timestamp":"2000"}]}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("")
                .body(listing.toResponseBody()).build()
        }.build()
        val source = SourceEntity(
            id = 3, name = "p", type = SourceType.XTREAM, url = "http://panel.test", username = "u", password = "p",
        )
        val stalker = StalkerClient(client)
        val reader = LiveEpgReader(
            fake<EpgDao> { null },
            EpgSourceStore(RuntimeEnvironment.getApplication()),
            fake<SourceDao> { source },
            XtreamClient(HttpClient(client)),
            StreamUrlResolver(StalkerAuthManager(stalker), stalker),
        )
        val channel = ChannelEntity(id = 5, sourceId = 3, name = "C", streamUrl = "http://panel.test/5.ts", remoteId = "5")
        suspend fun start(cust: SectionCustomizations, global: Int) =
            reader.providerProgrammes(channel, cust, global).single().startMs

        val none = SectionCustomizations()
        assertEquals(1_000_000L, start(none, 0))
        assertEquals("cached until dropped", 1_000_000L, start(none, 60))
        reader.clearCache() // the global offset moved
        assertEquals(1_000_000L + 60 * minute, start(none, 60))
        val own = SectionCustomizations(epgShifts = mapOf(CustomizeKeys.channel(channel) to "30"))
        reader.invalidate(channel.id) // this channel's offset moved
        assertEquals(1_000_000L + 30 * minute, start(own, 60))
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T> fake(crossinline answer: (String) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> answer(method.name) } as T
}
