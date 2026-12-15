package app.tunestream

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ShareTextTest {
    @Test
    fun oldestFirstWithLinksAndOptionalDetails() {
        val base = 1_762_720_000_000L // 2025-11-09 ~21:06 UTC; the exact clock text depends on the zone, so only its shape is checked
        val text = shareText(listOf(
            HistoryEntry(base + 300_000, "1", "Cooley's", emptyList(), 0.4f, 0, 0f, tempo = 115, key = "E Dorian"),
            HistoryEntry(base, "176|999", "The Sandymount", emptyList(), 0.4f, 0, 0f),
        ))
        val lines = text.lines()
        assert(lines[0].startsWith("Tunes heard ")) { lines[0] }
        assert(lines[1].startsWith("(Could not upload")) { lines[1] }
        assert(lines[3].matches(Regex("""\d\d:\d\d  The Sandymount  https://thesession\.org/tunes/176"""))) { lines[2] }
        assert(lines[4].matches(Regex("""\d\d:\d\d  Cooley's \(E Dorian, 115 bpm\)  https://thesession\.org/tunes/1"""))) { lines[3] }
        assertEquals("Identified with tunestream", lines.last())
        val linked = shareText(listOf(HistoryEntry(base, "1", "Cooley's", emptyList(), 0.4f, 0, 0f)), "https://x/s/abc").lines()
        assertEquals(listOf("https://x/s/abc"), linked.drop(1))
        assert(linked[0].endsWith("(1 tune)")) { linked[0] }
        assert(shareText(listOf(HistoryEntry(base, "1", "Cooley's", emptyList(), 0.4f, 0, 0f)), "https://x/s/abc", Venue(8720, "Carroll's, Galway")).startsWith("Tunes heard at Carroll's, Galway, "))
    }

    @Test
    fun uploadBodyIsOldestFirstWithOptionalFields() {
        val body = org.json.JSONObject(Share.body(listOf(
            HistoryEntry(2_000_000_000_000L, "1", "Cooley's", emptyList(), 0.4f, 0, 0f, tempo = 115, key = "E Dorian", dance = "reel"),
            HistoryEntry(1_000_000_000_000L, "176|999", "The Sandymount", emptyList(), 0.4f, 0, 0f),
        )))
        val tunes = body.getJSONArray("tunes")
        assertEquals("176", tunes.getJSONObject(0).getString("tune_id"))
        assert(!tunes.getJSONObject(0).has("key"))
        assertEquals(115, tunes.getJSONObject(1).getInt("tempo"))
        assertEquals("reel", tunes.getJSONObject(1).getString("dance"))
        assert(body.getString("day").matches(Regex("""\w{3} \d+ \w{3} \d{4}""")))
        assert(!body.has("session"))
    }

    @Test
    fun sessionLookupReplyBecomesTheUploadedSession() {
        // Shape of https://thesession.org/sessions/nearby?...&format=json, trimmed to the fields read.
        val venues = Share.venues("""{"pages":2,"sessions":[{"id":8720,"latitude":53.27,"venue":{"id":10501,"name":"Carroll's"},"town":{"id":195,"name":"Galway"}},{"id":968,"venue":{"name":"Monroe's"},"town":{"name":"Galway"}}]}""")
        assertEquals(listOf(Venue(8720, "Carroll's, Galway"), Venue(968, "Monroe's, Galway")), venues)
        val session = org.json.JSONObject(Share.body(listOf(HistoryEntry(1_000_000_000_000L, "1", "Cooley's", emptyList(), 0.4f, 0, 0f)), venues[0])).getJSONObject("session")
        assertEquals(8720, session.getInt("id"))
        assertEquals("Carroll's, Galway", session.getString("name"))
    }
}
