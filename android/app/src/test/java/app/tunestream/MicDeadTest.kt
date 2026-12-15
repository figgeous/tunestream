package app.tunestream

import org.junit.Assert.assertEquals
import org.junit.Test

class MicDeadTest {
    @Test
    fun readErrorsAndLongSilenceMeanReopen() {
        assertEquals(false, hasAudio(FloatArray(4), 4))
        assertEquals(true, hasAudio(floatArrayOf(0f, 0f, 1e-6f, 0f), 4))
        assertEquals("only the n samples just read count", false, hasAudio(floatArrayOf(0f, 0f, 1f), 2))
        assertEquals(false, hasAudio(FloatArray(4), -3))
        assertEquals("a read error reopens at once", true, micDead(-3, 0))
        assertEquals("a short silence is a gap between tunes", false, micDead(12_000, 4_000))
        assertEquals(true, micDead(12_000, 5_001))
    }
}
