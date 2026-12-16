package app.tunestream

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import java.net.URLEncoder
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** A session listed on thesession.org, named "venue, town". */
data class Venue(val id: Int, val name: String)

/** Posts a day's tunes to the share server (web/) and returns the page URL, or null if it fails; the text share still works without it. */
object Share {
    const val SERVER = "https://tunestream.tunestream-web.workers.dev"
    private val day = DateTimeFormatter.ofPattern("EEE d MMM yyyy")
    private val time = DateTimeFormatter.ofPattern("HH:mm")

    fun body(entries: List<HistoryEntry>, venue: Venue? = null): String {
        val zone = ZoneId.systemDefault()
        val sorted = entries.sortedBy { it.epochMillis }
        return JSONObject()
            .put("day", day.format(Instant.ofEpochMilli(sorted.first().epochMillis).atZone(zone)))
            .apply { venue?.let { put("session", JSONObject().put("id", it.id).put("name", it.name)) } }
            .put("tunes", JSONArray(sorted.map { e ->
                JSONObject().put("t", time.format(Instant.ofEpochMilli(e.epochMillis).atZone(zone))).put("name", e.name)
                    .put("tune_id", e.tuneId.substringBefore('|')).put("key", e.key).put("tempo", e.tempo).put("dance", e.dance)
            }))
            .toString()
    }

    /** The sessions in a thesession.org nearby/search reply, in the order given (nearest first for nearby). */
    fun venues(json: String): List<Venue> {
        val a = JSONObject(json).getJSONArray("sessions")
        return (0 until a.length()).map { a.getJSONObject(it) }.map { Venue(it.getInt("id"), "${it.getJSONObject("venue").getString("name")}, ${it.getJSONObject("town").getString("name")}") }
    }

    /** Sessions around the phone, or an empty list without a location fix; null when thesession.org can't be reached. Needs the coarse location permission. */
    suspend fun nearby(context: Context): List<Venue>? {
        val at = fix(context) ?: return emptyList()
        // Two decimals (about 1 km) is all a coarse fix is good for, and all thesession.org needs to know.
        return find("nearby?latlon=%.2f,%.2f&radius=5".format(Locale.US, at.latitude, at.longitude))
    }

    suspend fun search(query: String): List<Venue>? = find("search?q=" + URLEncoder.encode(query, "UTF-8"))

    private suspend fun find(path: String): List<Venue>? = withContext(Dispatchers.IO) {
        runCatching {
            val c = URL("https://thesession.org/sessions/$path&format=json").openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 15000
            venues(c.inputStream.bufferedReader().readText())
        }.getOrNull()
    }

    @SuppressLint("MissingPermission") // nearby() is only called once the permission is granted
    private suspend fun fix(context: Context): Location? = withTimeoutOrNull(8000) {
        suspendCancellableCoroutine { cont ->
            val lm = context.getSystemService(LocationManager::class.java)
            runCatching {
                LocationManagerCompat.getCurrentLocation(lm, LocationManager.NETWORK_PROVIDER, null as CancellationSignal?, ContextCompat.getMainExecutor(context)) { cont.resume(it) }
            }.onFailure { cont.resume(null) }
        }
    }

    /** The session picked the last time these tunes were shared. */
    fun savedVenue(context: Context, entries: List<HistoryEntry>): Venue? =
        context.getSharedPreferences("shares", Context.MODE_PRIVATE).getString("venue ${entries.minOf { it.epochMillis }}", null)
            ?.let { Venue(it.substringBefore(' ').toInt(), it.substringAfter(' ')) }

    /** Sharing the same session again updates the same page, so a link sent earlier shows the tunes added since. onRefused gets the server's reason when it turns the share away (429). */
    suspend fun upload(context: Context, entries: List<HistoryEntry>, venue: Venue? = null, onRefused: (String) -> Unit = {}): String? = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences("shares", Context.MODE_PRIVATE)
        val session = entries.minOf { it.epochMillis }.toString()
        prefs.edit().putString("venue $session", venue?.let { "${it.id} ${it.name}" }).apply()
        val saved = prefs.getString(session, null)?.split(' ')
        val payload = body(entries, venue)
        if (saved != null) {
            val (code, url) = request("PUT", "$SERVER/api/shares/${saved[0]}", payload, saved[1], onRefused)
            if (url != null) return@withContext url
            if (code != 404) return@withContext null
        }
        val (_, url) = request("POST", "$SERVER/api/shares", payload, onRefused = onRefused) { prefs.edit().putString(session, "${it.getString("url").substringAfterLast('/')} ${it.getString("token")}").apply() }
        url
    }

    /** Whether this day has a page on the server that this phone can edit or remove. */
    fun isShared(context: Context, entries: List<HistoryEntry>): Boolean =
        context.getSharedPreferences("shares", Context.MODE_PRIVATE).contains(entries.minOf { it.epochMillis }.toString())

    /** Takes the day's page down; true when it is gone (removed now, or already missing on the server). */
    suspend fun unshare(context: Context, entries: List<HistoryEntry>): Boolean = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences("shares", Context.MODE_PRIVATE)
        val session = entries.minOf { it.epochMillis }.toString()
        val (id, token) = prefs.getString(session, null)?.split(' ') ?: return@withContext true
        val code = runCatching {
            val c = URL("$SERVER/api/shares/$id").openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 15000
            c.requestMethod = "DELETE"
            c.setRequestProperty("Authorization", "Bearer $token")
            c.responseCode
        }.getOrDefault(0)
        (code == 200 || code == 404).also { gone -> if (gone) prefs.edit().remove(session).apply() }
    }

    /** Response code (0 when the request never got an answer) and the url from a 2xx JSON reply. */
    private fun request(method: String, url: String, payload: String, token: String? = null, onRefused: (String) -> Unit = {}, onReply: (JSONObject) -> Unit = {}): Pair<Int, String?> = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 15000
        c.requestMethod = method; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        c.outputStream.use { it.write(payload.toByteArray()) }
        if (c.responseCode == 429) onRefused(c.errorStream?.bufferedReader()?.readText()?.take(200) ?: "The share server is busy, try again later")
        if (c.responseCode / 100 != 2) return@runCatching c.responseCode to null
        val reply = JSONObject(c.inputStream.bufferedReader().readText())
        onReply(reply)
        c.responseCode to reply.getString("url")
    }.getOrDefault(0 to null)
}
