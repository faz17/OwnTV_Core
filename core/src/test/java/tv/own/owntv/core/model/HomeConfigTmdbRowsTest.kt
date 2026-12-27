package tv.own.owntv.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeConfigTmdbRowsTest {

    @Test
    fun `the TMDB rows are off in a new Home`() {
        val config = HomeConfig()
        assertTrue(config.visibleTmdbLists.isEmpty())
        assertTrue(config.showsTmdbRows)
        assertFalse(config.copy(hidden = config.hidden + HomeRow.TRENDING).showsTmdbRows)
    }

    @Test
    fun `a Home saved before the rows existed keeps them off and changes nothing else`() {
        val config = HomeConfig.fromJson("""{"order":["HERO","FAVORITE_MOVIES"],"hidden":["FAVORITE_MOVIES"]}""")
        assertEquals(HomeRow.tmdbLists + HomeRow.FAVORITE_MOVIES, config.hidden)
    }

    @Test
    fun `a row that was switched on stays on after saving and loading`() {
        val on = HomeConfig().let { it.copy(hidden = it.hidden - HomeRow.TMDB_TOP_RATED + HomeRow.TRENDING) }
        val loaded = HomeConfig.fromJson(on.toJson().toString())
        assertEquals(setOf(HomeRow.TMDB_TOP_RATED), loaded.visibleTmdbLists)
        assertTrue(HomeRow.TMDB_TOP_RATED in loaded.visibleOrder)
        assertTrue(loaded.showsTmdbRows)
    }
}
