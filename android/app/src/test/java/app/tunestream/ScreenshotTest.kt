package app.tunestream

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Renders the screen in fixed states to app/screenshots/. Run: gradle --no-daemon -q testDebugUnitTest -Proborazzi.test.record=true
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenshotTest {
    @get:Rule val rule = createComposeRule()

    private val hop = Hop(
        t = 42f,
        top = listOf(
            Candidate(0.41f, "1234", "1", "The Sligo Maid", "Adorian"),
            Candidate(0.22f, "5678", "2", "Sporting Paddy", "Dmajor"),
            Candidate(0.19f, "9012", "3", "The Maid Behind the Bar", "Dmajor"),
        ),
        contour = "", announced = "1234" to "The Sligo Maid", pending = null, shift = 0, tuneCents = -8f, tempoBpm = 112f, decodeMs = 5f, queryMs = 190f,
    )
    private val history = listOf(
        HistoryEntry(System.currentTimeMillis(), "1", "The Butterfly", listOf("The Butterfly"), 0.38f, 0, 4f, tempo = 120, key = "E minor", dance = "slip jig"),
        HistoryEntry(System.currentTimeMillis() - 600_000, "2", "Drowsy Maggie", listOf("Drowsy Maggie", "Dowsing Maggie"), 0.33f, 12, -3f, tempo = 110, key = "E Dorian", dance = "reel"),
        HistoryEntry(1_730_298_000_000, "3", "The Kesh", listOf("The Kesh", "The Kesh Jig", "Kincora Jig"), 0.45f, 0, 1f, dance = "jig"),
    )

    private fun shot(name: String, history: List<HistoryEntry>, state: ListenState) {
        rule.setContent { TunestreamTheme { TunestreamScreen(state, history, "0.1+test", {}, {}, {}) } }
        rule.onRoot().captureRoboImage("screenshots/$name.png")
    }

    @Test fun idle() = shot("1-idle", history, ListenState.Idle)
    @Test fun idleEmpty() = shot("1b-idle-empty", emptyList(), ListenState.Idle)
    @Test fun loading() = shot("0-loading", emptyList(), ListenState.Loading)
    @Test fun error() = shot("0b-error", history, ListenState.Error("microphone unavailable"))
    @Test fun listeningNoMatch() = shot("2-listening", history, ListenState.Listening("v", null, emptyList(), null))
    @Test fun micStalled() = shot("2b-mic-stalled", history, ListenState.Listening("v", null, emptyList(), null, micStalled = true))
    @Test fun batteryNotice() {
        rule.setContent { TunestreamTheme { TunestreamScreen(ListenState.Idle, history, "0.1+test", {}, {}, {}, batteryRestricted = true) } }
        rule.onRoot().captureRoboImage("screenshots/1c-battery-notice.png")
    }
    @Test fun maybe() = shot("3-maybe", history, ListenState.Listening("v", null, emptyList(), hop.copy(announced = null, pending = Triple("1234", "The Sligo Maid", 2))))
    @Test fun fading() = shot("4b-fading", history, ListenState.Listening("v", "1234" to "The Sligo Maid", listOf("The Sligo Maid"), hop.copy(staleHops = 3, pending = null), tempoBpm = 110, key = "A Dorian"))
    @Test fun changing() = shot("4c-changing", history, ListenState.Listening("v", "1234" to "The Sligo Maid", listOf("The Sligo Maid"), hop.copy(staleHops = 3, pending = Triple("9012", "The Maid Behind the Bar", 2)), tempoBpm = 110, key = "A Dorian"))
    @Test fun announced() = shot("4-announced", history, ListenState.Listening("v", "1234" to "The Sligo Maid", listOf("The Sligo Maid", "Sligo Maid", "Maid of Sligo", "Sligo Maids", "The Maid of Sligo", "Sligo"), hop, nextTune = NextTune("The Maid Behind the Bar", "D major", "4/4", "FAAB AFED|FAAB A2 de|fBBA Bcde|fBBA BcdA|"), tempoBpm = 110, key = "A Dorian"))
    @Test fun historyPage() {
        rule.setContent { TunestreamTheme { HistoryScreen(history, {}, {}) } }
        rule.onRoot().captureRoboImage("screenshots/6-history.png")
        rule.onNodeWithText("Drowsy Maggie").performClick()
        rule.onRoot().captureRoboImage("screenshots/6d-history-expanded.png")
        rule.onNodeWithText("Drowsy Maggie").performClick()
        rule.onAllNodesWithText("Clear")[0].performClick()
        rule.onRoot().captureRoboImage("screenshots/6b-history-clear-confirm.png")
    }
    @Test fun shareSessionPicker() {
        rule.setContent { TunestreamTheme { HistoryScreen(history, {}, {}) } }
        rule.mainClock.autoAdvance = false // the lookup spinner never goes idle
        rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Share", substring = true))[0].performClick()
        rule.mainClock.advanceTimeBy(500)
        com.github.takahirom.roborazzi.captureScreenRoboImage("screenshots/6e-share-session.png") // the dialog is its own window, so onRoot() can't see it
    }
    @Test fun historyEmpty() {
        rule.setContent { TunestreamTheme { HistoryScreen(emptyList(), {}, {}) } }
        rule.onRoot().captureRoboImage("screenshots/6c-history-empty.png")
    }
    @Test fun announcedWithDetails() {
        rule.setContent { TunestreamTheme { TunestreamScreen(ListenState.Listening("v", "1234" to "The Sligo Maid", listOf("The Sligo Maid", "Sligo Maid"), hop), history, "0.1+test", {}, {}, {}) } }
        rule.onNodeWithText("Details").performClick()
        rule.onRoot().captureRoboImage("screenshots/5-details.png")
    }
}
