package app.tunestream

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

data class HistoryEntry(val epochMillis: Long, val tuneId: String, val name: String, val aliases: List<String>, val score: Float, val shift: Int, val cents: Float, val tempo: Int? = null, val key: String? = null, val dance: String? = null)

/** Announced tunes, newest first, persisted as JSON in app storage. Never audio. */
object History {
    private val _entries = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val entries: StateFlow<List<HistoryEntry>> = _entries
    private var file: File? = null

    @Synchronized
    fun load(context: Context) {
        if (file != null) return
        val f = File(context.applicationContext.filesDir, "history.json").also { file = it }
        if (!f.exists()) return
        _entries.value = runCatching { JSONArray(f.readText()) }.getOrDefault(JSONArray()).let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it).toEntry() }
        }
    }

    @Synchronized
    fun add(entry: HistoryEntry) = save(listOf(entry) + _entries.value)

    /** Median tempo of the newest entry, rewritten as more of the tune is heard. */
    @Synchronized
    fun setLatestTempo(bpm: Int) {
        val list = _entries.value
        if (list.isNotEmpty() && list[0].tempo != bpm) save(listOf(list[0].copy(tempo = bpm)) + list.drop(1))
    }

    @Synchronized
    fun remove(entries: Collection<HistoryEntry>) {
        val gone = entries.map { it.epochMillis }.toSet()
        save(_entries.value.filter { it.epochMillis !in gone })
    }

    private fun save(list: List<HistoryEntry>) {
        _entries.value = list
        file?.writeText(JSONArray(list.map { it.toJson() }).toString())
    }

    private fun HistoryEntry.toJson() = JSONObject()
        .put("t", epochMillis).put("tune_id", tuneId).put("name", name).put("aliases", JSONArray(aliases))
        .put("score", score.toDouble()).put("shift", shift).put("cents", cents.toDouble()).put("tempo", tempo).put("key", key).put("dance", dance)

    private fun JSONObject.toEntry(): HistoryEntry {
        val a = optJSONArray("aliases") ?: JSONArray()
        return HistoryEntry(
            getLong("t"), getString("tune_id"), getString("name"), (0 until a.length()).map { a.getString(it) },
            getDouble("score").toFloat(), optInt("shift", 0), optDouble("cents", 0.0).toFloat(),
            if (isNull("tempo")) null else getInt("tempo"),
            optString("key").ifEmpty { null },
            optString("dance").ifEmpty { null },
        )
    }
}
