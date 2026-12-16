package app.tunestream

import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryDaysTest {
    private fun e(t: Long) = HistoryEntry(t, "1", "x", emptyList(), 0f, 0, 0f)

    @Test
    fun splitsADayAtGapsOverThreeHours() {
        val noon = 1_762_686_000_000L // 2025-11-09 12:00 UTC
        val h = 3_600_000L
        val days = historyDays(listOf(e(noon + 9 * h), e(noon + 8 * h), e(noon + 2 * h), e(noon), e(noon - 30 * h)), now = noon + 10 * h)
        assertEquals(3, days.size)
        assertEquals(listOf(2, 2, 1), days.map { it.second.size })
        assert(days[0].first.startsWith("Today, ")) { days[0].first }
        assertEquals(noon + 8 * h, days[0].second.last().epochMillis)
        assertEquals("Yesterday", days[2].first)
    }

    @Test
    fun aSessionPastMidnightIsOneCardNamedForTheDayItStarted() {
        val zone = java.time.ZoneId.systemDefault()
        val midnight = java.time.LocalDate.of(2026, 11, 22).atStartOfDay(zone).toInstant().toEpochMilli()
        val m = 60_000L
        // Newest first, as History keeps them: 19:59, 22:00 and 23:50 on the 21st, 00:06 and 00:08 on the 22nd.
        val entries = listOf(e(midnight + 8 * m), e(midnight + 6 * m), e(midnight - 10 * m), e(midnight - 120 * m), e(midnight - 241 * m))
        val days = historyDays(entries, now = midnight + 10 * m)
        assertEquals(listOf("Yesterday"), days.map { it.first })
        assertEquals(5, days[0].second.size)
        // The share is keyed by the session's first tune (Share.upload), and its text names the same day as the card.
        assertEquals(midnight - 241 * m, days[0].second.minOf { it.epochMillis })
        assert(shareText(days[0].second).lines()[0].contains(" 21 ")) { shareText(days[0].second) }
    }

    @Test
    fun homeCardFollowsTheSessionPastMidnight() {
        val zone = java.time.ZoneId.systemDefault()
        val midnight = java.time.LocalDate.of(2026, 11, 22).atStartOfDay(zone).toInstant().toEpochMilli()
        val m = 60_000L
        val session = listOf(e(midnight + 8 * m), e(midnight + 6 * m), e(midnight - 10 * m), e(midnight - 120 * m))
        val earlier = listOf(e(midnight - 26 * 60 * m)) // the day before: a separate session
        assertEquals("Heard today" to session, historyView(session + earlier, now = midnight + 10 * m))
        assertEquals("Heard today" to session, historyView(session + earlier, now = midnight + 15 * 60 * m)) // 00:06 and 00:08 were today
        assertEquals("Heard last time" to session, historyView(session + earlier, now = midnight + 24 * 60 * m + 10 * m))
        assertEquals("Heard today" to emptyList<HistoryEntry>(), historyView(emptyList(), now = midnight))
    }
}
