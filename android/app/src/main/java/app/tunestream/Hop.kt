package app.tunestream

import org.json.JSONObject

data class Candidate(val score: Float, val tuneId: String, val settingId: String, val name: String, val mode: String, val dance: String = "")

/** "Edorian" -> "E Dorian", "Gmajor" -> "G major". */
fun keyName(mode: String): String = mode.replace(Regex("^([A-G][b#]?)(.+)$")) { m ->
    val q = m.groupValues[2]
    m.groupValues[1] + " " + if (q == "major" || q == "minor") q else q.replaceFirstChar(Char::titlecase)
}

private val SMALL_WORDS = setOf("of", "the", "a", "an", "and", "in", "on", "to", "for", "at", "na")

/** The index stores names lower-cased in "x, the" form; show "The X". */
fun displayName(raw: String): String {
    var s = raw.trim()
    val m = Regex("^(.*), (the|a|an)$", RegexOption.IGNORE_CASE).find(s)
    if (m != null) s = m.groupValues[2] + " " + m.groupValues[1]
    return s.split(" ").mapIndexed { i, w -> if (i > 0 && w in SMALL_WORDS) w else w.replaceFirstChar(Char::titlecase) }.joinToString(" ")
}

data class Hop(val t: Float, val top: List<Candidate>, val contour: String, val announced: Pair<String, String>?, val staleHops: Int = 0, val pending: Triple<String, String, Int>?, val shift: Int, val tuneCents: Float, val tempoBpm: Float?, val decodeMs: Float, val queryMs: Float) {
    companion object {
        fun fromJson(o: JSONObject): Hop {
            val top = o.getJSONArray("top")
            val ann = o.optJSONArray("announced")
            val pend = o.optJSONArray("pending")
            return Hop(
                t = o.getDouble("t").toFloat(),
                top = (0 until top.length()).map { i ->
                    val c = top.getJSONObject(i)
                    Candidate(c.getDouble("score").toFloat(), c.getString("tune_id"), c.getString("setting_id"), displayName(c.getString("name")), c.optString("mode"), c.optString("dance"))
                },
                contour = o.getString("contour"),
                announced = ann?.let { it.getString(0) to displayName(it.getString(1)) },
                staleHops = o.optInt("stale_hops", 0),
                pending = pend?.let { Triple(it.getString(0), displayName(it.getString(1)), it.getInt(2)) },
                shift = o.optInt("shift", 0),
                tuneCents = o.optDouble("tune_cents", 0.0).toFloat(),
                tempoBpm = if (o.isNull("tempo_bpm")) null else o.getDouble("tempo_bpm").toFloat(),
                decodeMs = o.getDouble("decode_ms").toFloat(),
                queryMs = o.getDouble("query_ms").toFloat(),
            )
        }
    }
}
