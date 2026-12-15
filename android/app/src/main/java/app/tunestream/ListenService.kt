package app.tunestream

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps the mic open while the app listens, as a foreground service so the OS
 * doesn't kill it when the screen is off. Audio is analysed in memory and never stored.
 */
class ListenService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        History.load(this)
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(NOTIFICATION_ID, notification())
        if (state.value is ListenState.Idle) listen()
        return START_NOT_STICKY
    }

    @Suppress("MissingPermission") // the activity requests RECORD_AUDIO before starting the service
    private fun listen() = scope.launch {
        state.value = ListenState.Loading
        NextTunes.load(this@ListenService)
        val json = assets.open("folkfriend-non-user-data.json").bufferedReader().readText()
        Detector(json).use { detector ->
            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            fun open() = AudioRecord(
                MediaRecorder.AudioSource.UNPROCESSED.takeIf { Build.VERSION.SDK_INT >= 24 } ?: MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT, maxOf(minBuf, SAMPLE_RATE),
            ).also { if (it.state == AudioRecord.STATE_INITIALIZED) it.startRecording() }
            var record = open()
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                state.value = ListenState.Error("microphone unavailable")
                return@use
            }
            state.value = ListenState.Listening(detector.version, null, emptyList(), null)
            val chunk = FloatArray(SAMPLE_RATE / 4)
            val tempos = ArrayList<Float>()
            // Keeps the CPU on with the screen off; some phones doze a foreground service without it.
            val wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tunestream:listen").apply { acquire() }
            var lastAudio = SystemClock.elapsedRealtime()
            var stalled = false
            lastRead = lastAudio
            // A blocking read that never returns can't notice itself: stopping the recorder makes it return.
            val watchdog = launch {
                while (isActive) {
                    delay(1000)
                    if (SystemClock.elapsedRealtime() - lastRead > MIC_DEAD_MS) runCatching { record.stop() }
                }
            }
            try {
                while (isActive) {
                    val n = record.read(chunk, 0, chunk.size, AudioRecord.READ_BLOCKING)
                    val now = SystemClock.elapsedRealtime()
                    lastRead = now
                    val audio = hasAudio(chunk, n)
                    if (audio) { lastAudio = now; stalled = false }
                    val dead = !audio && micDead(n, now - lastAudio)
                    if (dead) stalled = true
                    (state.value as? ListenState.Listening)?.let { if (it.micStalled != stalled) publish(it.copy(micStalled = stalled)) }
                    if (dead) {
                        // Read error, or silenced (all-zero) input for seconds: the OS took the mic away. Reopen it,
                        // and give the new recorder the same few seconds before trying again.
                        runCatching { record.stop() }
                        record.release()
                        delay(1000)
                        record = open()
                        lastRead = SystemClock.elapsedRealtime()
                        lastAudio = lastRead
                        continue
                    }
                    if (n <= 0) continue
                    for (hop in detector.push(if (n == chunk.size) chunk else chunk.copyOf(n))) {
                        val aliases = hop.announced?.let { detector.aliases(it.first).map(::displayName) } ?: emptyList()
                        val match = hop.announced?.let { a -> hop.top.firstOrNull { it.tuneId == a.first } }
                        val key = match?.mode?.let(::keyName)
                        // Pick the suggestion once per announcement so it does not flicker between hops.
                        val prev = state.value as? ListenState.Listening
                        val nextTune = hop.announced?.let { if (it.first == prev?.announced?.first) prev.nextTune else NextTunes.suggest(it.first) }
                        if (hop.announced?.first != prev?.announced?.first) tempos.clear()
                        if (hop.announced != null) hop.tempoBpm?.let(tempos::add)
                        publish(ListenState.Listening(detector.version, hop.announced, aliases, hop, nextTune, hop.tempoBpm?.takeIf { hop.announced != null }?.let(::roundTempo), key ?: prev?.key?.takeIf { hop.announced?.first == prev.announced?.first }, stalled))
                        hop.announced?.let { (id, name) ->
                            if (History.entries.value.firstOrNull()?.tuneId != id) {
                                History.add(HistoryEntry(System.currentTimeMillis(), id, name, aliases, hop.top.firstOrNull()?.score ?: 0f, hop.shift, hop.tuneCents, key = key, dance = match?.dance?.ifEmpty { null }))
                            }
                            if (tempos.isNotEmpty()) History.setLatestTempo(roundTempo(tempos.sorted()[tempos.size / 2]))
                        }
                    }
                }
            } finally {
                watchdog.cancel()
                wakeLock.release()
                runCatching { record.stop() }
                record.release()
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        state.value = ListenState.Idle
        super.onDestroy()
    }

    private fun notification(state: ListenState = ListenState.Idle): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Listening", NotificationManager.IMPORTANCE_LOW))
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, ListenService::class.java).setAction(ACTION_STOP), flags)
        val listening = state as? ListenState.Listening
        val (title, text) = when {
            listening?.micStalled == true -> "Microphone stopped delivering audio" to "Trying to reopen it. If this stays, stop and start again."
            listening?.announced != null -> listening.announced.second to listOfNotNull(
                listening.tempoBpm?.let { "$it bpm" },
                listening.nextTune?.let { "often followed by ${it.name}" },
            ).joinToString(" · ").ifEmpty { "Identified" }
            listening?.lastHop?.pending != null -> "Tunestream is listening" to "Possibly ${listening.lastHop.pending.second}"
            else -> "Tunestream is listening" to "Microphone is live. Nothing is recorded or stored."
        }
        return Notification.Builder(this, CHANNEL)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    /** Mirrors the screen into the notification so a pocketed phone still tells you the tune. */
    private fun publish(state: ListenState) {
        ListenService.state.value = state
        // Only redraw on a change of tune, tempo or suggestion, not every 2 s hop.
        val key = (state as? ListenState.Listening)?.let { listOf(it.announced?.first, it.tempoBpm, it.lastHop?.pending?.first, it.micStalled) }
        if (key != lastNotified) {
            lastNotified = key
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(state))
        }
    }
    private var lastNotified: List<Any?>? = null
    @Volatile private var lastRead = 0L

    companion object {
        const val SAMPLE_RATE = 48_000
        private const val CHANNEL = "listen"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "app.tunestream.STOP"
        const val MIC_DEAD_MS = 5_000L

        /** Single shared state; the UI collects it, the service writes it. */
        val state: MutableStateFlow<ListenState> = MutableStateFlow(ListenState.Idle)

        fun start(context: Context) {
            val intent = Intent(context, ListenService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }

        fun stop(context: Context) = context.startService(Intent(context, ListenService::class.java).setAction(ACTION_STOP))
    }
}

/** A live microphone never delivers exact zeros; a silenced one delivers nothing else. */
fun hasAudio(chunk: FloatArray, n: Int): Boolean = (0 until n).any { chunk[it] != 0f }

/** The microphone needs reopening: a read error, or no real audio for [ListenService.MIC_DEAD_MS]. */
fun micDead(n: Int, sinceAudioMs: Long): Boolean = n < 0 || sinceAudioMs > ListenService.MIC_DEAD_MS

/** Session players talk in fives: 112 reads as 110. */
fun roundTempo(bpm: Float): Int = (Math.round(bpm / 5f) * 5)

sealed interface ListenState {
    data object Idle : ListenState
    data object Loading : ListenState
    data class Error(val message: String) : ListenState
    data class Listening(val version: String, val announced: Pair<String, String>?, val aliases: List<String>, val lastHop: Hop?, val nextTune: NextTune? = null, val tempoBpm: Int? = null, val key: String? = null, val micStalled: Boolean = false) : ListenState
}
