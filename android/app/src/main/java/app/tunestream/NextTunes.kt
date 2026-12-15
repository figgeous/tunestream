package app.tunestream

import android.content.Context
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

/** Tunes commonly played after a given tune, from thesession.org sets (built by scripts/build-next-tunes.py). */
data class NextTune(val name: String, val key: String?, val meter: String? = null, val bars: String? = null)

object NextTunes {
    private var table: JSONObject? = null

    @Synchronized
    fun load(context: Context) {
        if (table == null) table = JSONObject(context.assets.open("next-tunes.json").bufferedReader().readText())
    }

    /** One follower name, picked at random weighted by how often it follows, or null when the tune has no data. */
    fun suggest(tuneId: String, random: Random = Random.Default): NextTune? {
        val followers: JSONArray = table?.optJSONArray(tuneId) ?: return null
        val total = (0 until followers.length()).sumOf { followers.getJSONArray(it).getInt(2) }
        var r = random.nextInt(total)
        for (i in 0 until followers.length()) {
            val f = followers.getJSONArray(i)
            r -= f.getInt(2)
            if (r < 0) return f.toNextTune()
        }
        return followers.getJSONArray(followers.length() - 1).toNextTune()
    }

    private fun JSONArray.toNextTune() = NextTune(getString(1), if (length() > 3) keyName(getString(3)) else null, optString(4).ifEmpty { null }, optString(5).ifEmpty { null })
}
