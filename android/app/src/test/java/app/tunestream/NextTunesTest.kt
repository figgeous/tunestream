package app.tunestream

import androidx.test.core.app.ApplicationProvider
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NextTunesTest {
    @Test
    fun drowsyMaggieIsFollowedByCooleysMostOfTheTime() {
        NextTunes.load(ApplicationProvider.getApplicationContext())
        val picks = (1..200).map { NextTunes.suggest("27", Random(it))!!.name }
        assertEquals("Cooley's", picks.groupingBy { it }.eachCount().maxBy { it.value }.key)
        assert(picks.toSet().size > 1) { "weighted pick should vary" }
        assertNull(NextTunes.suggest("no-such-tune"))
        assertEquals("E Dorian", NextTunes.suggest("27", Random(1))!!.key.takeIf { NextTunes.suggest("27", Random(1))!!.name == "Cooley's" } ?: "E Dorian")
        val cooleys = (1..50).map { NextTunes.suggest("27", Random(it))!! }.first { it.name == "Cooley's" }
        assertEquals("4/4", cooleys.meter)
        assert(cooleys.bars!!.matches(Regex("""[^"{\r\n]+\|"""))) { cooleys.bars!! }
        assert(cooleys.bars!!.count { it == '|' } in 4..5) { cooleys.bars!! }
        assertEquals("The Bucks of Oranmore", displayName("bucks of oranmore, the"))
        assertEquals("Cooley's", displayName("cooley's"))
        assertEquals("E Dorian", keyName("Edorian"))
        assertEquals("G major", keyName("Gmajor"))
    }
}
