package app.tunestream

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Share
import android.Manifest
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// shadcn/ui "neutral" dark tokens, converted from oklch.
private val Background = Color(0xFF0A0A0A)
private val Foreground = Color(0xFFFAFAFA)
private val CardBg = Color(0xFF171717)
private val Border = Color(0x1AFFFFFF)
private val MutedBg = Color(0xFF262626)
private val MutedFg = Color(0xFFA1A1A1)
private val Primary = Color(0xFFE5E5E5)
private val PrimaryFg = Color(0xFF171717)
private val Destructive = Color(0xFFEF4444)
private val Live = Color(0xFF22C55E)
private val Radius = 10.dp

private val Scheme = darkColorScheme(
    primary = Primary, onPrimary = PrimaryFg,
    background = Background, onBackground = Foreground,
    surface = Background, onSurface = Foreground,
    surfaceVariant = CardBg, onSurfaceVariant = MutedFg,
    outline = Border, outlineVariant = Border,
    error = Destructive,
)

private val Type = Typography().let { t ->
    t.copy(
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.25).sp),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.Medium),
        labelMedium = t.labelMedium.copy(fontWeight = FontWeight.Medium),
    )
}

@Composable
fun TunestreamTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = Type) {
        Surface(Modifier.fillMaxSize(), color = Background, content = content)
    }
}

@Composable
fun TunestreamScreen(
    state: ListenState,
    history: List<HistoryEntry>,
    version: String,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenHistory: () -> Unit,
    batteryRestricted: Boolean = false,
    onBatterySettings: () -> Unit = {},
) {
    val uriHandler = LocalUriHandler.current
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
        Row(Modifier.padding(start = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            // Foreground, not the brand green: green on this screen means a tune is identified.
            Icon(painterResource(R.drawable.ic_mark), contentDescription = null, tint = Foreground, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(9.dp))
            Text("Tunestream", style = MaterialTheme.typography.titleLarge)
        }
        when (state) {
            ListenState.Idle -> IdleCard(onStart)
            ListenState.Loading -> StatusCard { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MutedFg); Spacer(Modifier.width(10.dp)); Text("Loading tune index…", color = MutedFg) }
            is ListenState.Error -> ErrorCard(state.message, onStart)
            is ListenState.Listening -> ListeningCard(state, onStop)
        }
        if (batteryRestricted) Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Battery optimisation can stop listening mid-session.", style = MaterialTheme.typography.labelMedium, color = MutedFg, modifier = Modifier.weight(1f))
            TextButton(onClick = onBatterySettings) { Text("Turn off", style = MaterialTheme.typography.labelMedium) }
        }
        Spacer(Modifier.height(16.dp))
        HistoryLink(history, onOpenHistory)
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                if (state is ListenState.Listening && !state.micStalled) "Microphone is live · analysed on this phone, never stored" else "Audio is analysed on this phone and never stored",
                style = MaterialTheme.typography.labelSmall, color = MutedFg, modifier = Modifier.weight(1f),
            )
            // Licence notices (GPL-3, ODbL for The Session's data) live on the server page so they can be corrected without a release.
            Text("Credits · v$version", style = MaterialTheme.typography.labelSmall, color = MutedFg, modifier = Modifier.clickable { uriHandler.openUri("${Share.SERVER}/credits") })
        }
    }
}

/** shadcn Card: 1 px border, card background, radius-lg, no elevation. */
@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth()
            .background(CardBg, RoundedCornerShape(Radius))
            .border(1.dp, Border, RoundedCornerShape(Radius))
            .padding(20.dp),
        content = content,
    )
}

/** shadcn Badge (outline): a status pill with an optional live dot. One shape for every state, so status is read in one place. */
@Composable
private fun StatusBadge(text: String, dot: Color? = null, pulse: Boolean = false) {
    Row(
        Modifier.border(1.dp, Border, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot != null) {
            val alpha = if (pulse) rememberInfiniteTransition(label = "live").animateFloat(0.4f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "a").value else 1f
            Box(Modifier.size(7.dp).alpha(alpha).background(dot, CircleShape))
            Spacer(Modifier.width(7.dp))
        }
        Text(text, style = MaterialTheme.typography.labelMedium, color = Foreground)
    }
}

@Composable
private fun Label(text: String) = Text(text, style = MaterialTheme.typography.labelMedium, color = MutedFg)

@Composable
private fun IdleCard(onStart: () -> Unit) = Card {
    Text("Hear a tune you don't know?", style = MaterialTheme.typography.headlineMedium)
    Spacer(Modifier.height(6.dp))
    Text("Start listening and Tunestream names the tune, then suggests what is usually played next.", style = MaterialTheme.typography.bodyMedium, color = MutedFg)
    Spacer(Modifier.height(20.dp))
    Button(onClick = onStart, Modifier.fillMaxWidth().height(44.dp), shape = RoundedCornerShape(Radius)) {
        Text("Start listening", style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun StatusCard(content: @Composable () -> Unit) = Card {
    Row(verticalAlignment = Alignment.CenterVertically) { content() }
}

@Composable
private fun ErrorCard(message: String, onRetry: () -> Unit) = Card {
    StatusBadge("Not listening", dot = Destructive)
    Spacer(Modifier.height(12.dp))
    Text("Couldn't start listening", style = MaterialTheme.typography.titleLarge)
    Spacer(Modifier.height(4.dp))
    Text("$message. Check that no other app is using the microphone, then try again.", style = MaterialTheme.typography.bodyMedium, color = MutedFg)
    Spacer(Modifier.height(16.dp))
    OutlinedButton(onClick = onRetry, shape = RoundedCornerShape(Radius), border = BorderStroke(1.dp, Border)) { Text("Try again", color = Foreground) }
}

@Composable
private fun ListeningCard(s: ListenState.Listening, onStop: () -> Unit) = Card {
    var details by rememberSaveable { mutableStateOf(false) }
    val hop = s.lastHop
    val announced = s.announced?.second
    val pending = hop?.pending
    // The detector has stopped hearing the announced tune: keep the name but let it fade,
    // and bring the candidate replacing it forward as its confirmation grows.
    val fading = announced != null && (hop?.staleHops ?: 0) >= 2

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        when {
            s.micStalled -> StatusBadge("No audio", dot = Destructive)
            fading -> StatusBadge(if (pending != null) "Changing" else "Fading", dot = Live, pulse = true)
            announced != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                StatusBadge("Identified", dot = Live)
                s.tempoBpm?.let { Spacer(Modifier.width(8.dp)); StatusBadge("$it bpm") }
            }
            pending != null -> StatusBadge("Possible match", dot = Live, pulse = true)
            else -> StatusBadge("Listening", dot = Live, pulse = true)
        }
        if (hop != null) TextButton(onClick = { details = !details }, contentPadding = ButtonDefaults.TextButtonContentPadding) {
            Text(if (details) "Hide details" else "Details", style = MaterialTheme.typography.labelMedium, color = MutedFg)
        }
    }
    Spacer(Modifier.height(16.dp))

    when {
        s.micStalled -> {
            Text("Microphone stopped delivering audio", style = MaterialTheme.typography.headlineMedium, color = MutedFg)
            Spacer(Modifier.height(4.dp))
            Text("Trying to reopen it. If this stays, stop and start listening again.", style = MaterialTheme.typography.bodyMedium, color = MutedFg)
        }
        announced != null -> {
            Text(announced, style = MaterialTheme.typography.headlineMedium, color = if (fading) MutedFg else Foreground)
            listOfNotNull(s.key, alsoKnownAs(s.aliases.drop(1))).takeIf { it.isNotEmpty() && !fading }?.let {
                Spacer(Modifier.height(4.dp))
                Text(it.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MutedFg)
            }
            if (fading && pending != null) {
                Spacer(Modifier.height(12.dp))
                Text(pending.second, style = MaterialTheme.typography.headlineMedium, color = if (pending.third >= 2) Foreground else MutedFg)
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ConfirmDots(pending.third)
                    Spacer(Modifier.width(8.dp))
                    Text("Confirming, ${pending.third} of 3", style = MaterialTheme.typography.labelMedium, color = MutedFg)
                }
            }
            if (!fading) s.nextTune?.let {
                Spacer(Modifier.height(16.dp))
                Label("Often played next")
                Spacer(Modifier.height(2.dp))
                Text(listOfNotNull(it.name, it.key, it.meter).joinToString("  ·  "), style = MaterialTheme.typography.titleMedium)
                // Opening bars in ABC, enough to start the tune from; a long line wraps at a bar line, never inside a bar.
                it.bars?.let { bars -> Text(bars.replace(' ', '\u00A0').replace("|", "|\u200B"), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace, color = MutedFg) }
            }
        }
        pending != null -> {
            Text(pending.second, style = MaterialTheme.typography.headlineMedium, color = MutedFg)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                ConfirmDots(pending.third)
                Spacer(Modifier.width(8.dp))
                Text("Confirming, ${pending.third} of 3", style = MaterialTheme.typography.labelMedium, color = MutedFg)
            }
        }
        else -> {
            Text("Waiting for a tune", style = MaterialTheme.typography.headlineMedium, color = MutedFg)
            Spacer(Modifier.height(4.dp))
            Text("Hold the phone towards the music. A name usually appears within ten seconds.", style = MaterialTheme.typography.bodyMedium, color = MutedFg)
        }
    }

    AnimatedVisibility(details && hop != null) {
        Column(Modifier.padding(top = 16.dp)) {
            HorizontalDivider(color = Border)
            Spacer(Modifier.height(12.dp))
            Label("Best matches this moment")
            Spacer(Modifier.height(6.dp))
            hop!!.top.forEach { c ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(c.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(12.dp))
                    Text("%.2f".format(c.score), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MutedFg)
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "%.0f s in · shift %+d · tuning %+.0f cents · decode %.0f ms · match %.0f ms".format(hop.t, hop.shift, hop.tuneCents, hop.decodeMs, hop.queryMs),
                style = MaterialTheme.typography.labelSmall, color = MutedFg,
            )
        }
    }

    Spacer(Modifier.height(20.dp))
    OutlinedButton(onClick = onStop, Modifier.fillMaxWidth().height(40.dp), shape = RoundedCornerShape(Radius), border = BorderStroke(1.dp, Border)) {
        Text("Stop listening", color = Foreground)
    }
}

@Composable
private fun ConfirmDots(streak: Int, total: Int = 3) {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        repeat(total) { i -> Box(Modifier.size(7.dp).background(if (i < streak) Foreground else MutedBg, CircleShape)) }
    }
}

private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")
private const val MAX_ALIASES = 3

/** "Also known as A, B, C and 4 more", capped so a tune with 30 names cannot flood the card. */
/** Letter and colour for a thesession dance type; null for unknown or missing. */
fun danceStyle(dance: String?): Pair<String, Color>? = when (dance) {
    "reel" -> "R" to Color(0xFF4ADE80)
    "jig" -> "J" to Color(0xFF60A5FA)
    "hornpipe" -> "H" to Color(0xFFFBBF24)
    "polka" -> "P" to Color(0xFFF472B6)
    "slide" -> "S" to Color(0xFFA78BFA)
    "slip jig" -> "SJ" to Color(0xFF2DD4BF)
    "waltz" -> "W" to Color(0xFFFB923C)
    "march" -> "M" to Color(0xFFF87171)
    "barndance" -> "B" to Color(0xFFA3E635)
    "strathspey" -> "St" to Color(0xFF22D3EE)
    "mazurka" -> "Mz" to Color(0xFFE879F9)
    "three-two" -> "3/2" to Color(0xFF818CF8)
    else -> null
}

private fun alsoKnownAs(aliases: List<String>): String? {
    if (aliases.isEmpty()) return null
    val shown = aliases.take(MAX_ALIASES).joinToString(", ")
    val more = aliases.size - MAX_ALIASES
    return "Also known as $shown" + if (more > 0) " and $more more" else ""
}

/** Today's tunes under "Heard today"; otherwise the most recent day's under "Heard last time". */
fun historyView(entries: List<HistoryEntry>, now: Long = System.currentTimeMillis()): Pair<String, List<HistoryEntry>> {
    val day = { ms: Long -> Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate() }
    val today = entries.filter { day(it.epochMillis) == day(now) }
    if (today.isNotEmpty()) return "Heard today" to today
    val last = entries.firstOrNull()?.let { latest -> entries.filter { day(it.epochMillis) == day(latest.epochMillis) } } ?: emptyList()
    return (if (last.isEmpty()) "Heard today" else "Heard last time") to last
}

/** Row that opens the history page: title, a one-line summary of what is there, and a chevron (recognition over recall). */
@Composable
private fun HistoryLink(all: List<HistoryEntry>, onOpen: () -> Unit) {
    val (title, entries) = historyView(all)
    Row(
        Modifier.fillMaxWidth().background(CardBg, RoundedCornerShape(Radius)).border(1.dp, Border, RoundedCornerShape(Radius))
            .clickable(onClick = onOpen).padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(2.dp))
            Text(
                when (entries.size) {
                    0 -> "Nothing yet"
                    1 -> entries[0].name
                    else -> "${entries[0].name} and ${entries.size - 1} more"
                },
                style = MaterialTheme.typography.bodyMedium, color = MutedFg, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Open history", tint = MutedFg)
    }
}

/** One card per session, newest first: entries split where more than three hours pass between tunes, labelled Today / Yesterday / weekday and date by the day the session started (so one that runs past midnight stays one card). */
fun historyDays(entries: List<HistoryEntry>, now: Long = System.currentTimeMillis()): List<Pair<String, List<HistoryEntry>>> {
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val sessions = ArrayList<MutableList<HistoryEntry>>()
    for (e in entries.sortedByDescending { it.epochMillis }) {
        if (sessions.isEmpty() || sessions.last().last().epochMillis - e.epochMillis > SESSION_GAP_MS) sessions.add(mutableListOf(e)) else sessions.last().add(e)
    }
    return sessions.groupBy { Instant.ofEpochMilli(it.last().epochMillis).atZone(zone).toLocalDate() }
        .flatMap { (day, started) ->
            val label = when {
                day == today -> "Today"
                day == today.minusDays(1) -> "Yesterday"
                day.year == today.year -> dayFormat.format(day)
                else -> dayYearFormat.format(day)
            }
            if (started.size == 1) listOf(label to started[0])
            else started.map { s -> "$label, ${timeFormat.format(Instant.ofEpochMilli(s.last().epochMillis).atZone(zone))}" to s }
        }
}

private const val SESSION_GAP_MS = 3 * 60 * 60 * 1000L
private val dayFormat = DateTimeFormatter.ofPattern("EEE d MMM")
private val dayYearFormat = DateTimeFormatter.ofPattern("EEE d MMM yyyy")

/** What the share sheet sends: the page link when the upload worked, else the day's tunes as plain text with thesession links. */
fun shareText(entries: List<HistoryEntry>, url: String? = null, venue: Venue? = null): String {
    val zone = ZoneId.systemDefault()
    val day = dayYearFormat.format(Instant.ofEpochMilli(entries.minOf { it.epochMillis }).atZone(zone)) // the day the session started, as on the page (Share.body)
    val n = if (entries.size == 1) "1 tune" else "${entries.size} tunes"
    val heard = "Tunes heard ${venue?.let { "at ${it.name}, " } ?: ""}$day"
    if (url != null) return "$heard ($n)\n$url"
    val lines = entries.sortedBy { it.epochMillis }.map { e ->
        val extra = listOfNotNull(e.key, e.tempo?.let { "$it bpm" }).joinToString(", ")
        "${timeFormat.format(Instant.ofEpochMilli(e.epochMillis).atZone(zone))}  ${e.name}" +
            (if (extra.isEmpty()) "" else " ($extra)") + "  https://thesession.org/tunes/${e.tuneId.substringBefore('|')}"
    }
    return "$heard\n(Could not upload the list, so here it is as text.)\n\n" + lines.joinToString("\n") + "\n\nIdentified with tunestream"
}

@Composable
fun HistoryScreen(all: List<HistoryEntry>, onBack: () -> Unit, onClearDay: (List<HistoryEntry>) -> Unit) {
    val days = historyDays(all)
    var expanded by rememberSaveable { mutableStateOf<Long?>(null) }
    var confirmClear by rememberSaveable { mutableStateOf<String?>(null) }
    var sharing by remember { mutableStateOf<Pair<String, List<HistoryEntry>>?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    sharing?.let { (label, entries) ->
        val unshare = {
            sharing = null
            scope.launch { Toast.makeText(context, if (Share.unshare(context, entries)) "Link removed" else "Could not remove the link, try again later", Toast.LENGTH_SHORT).show() }
            Unit
        }
        SessionPicker(Share.savedVenue(context, entries), onDismiss = { sharing = null }, onUnshare = unshare.takeIf { Share.isShared(context, entries) }) { venue ->
            sharing = null
            scope.launch {
                var refused: String? = null
                val url = Share.upload(context, entries, venue) { refused = it }
                refused?.let { Toast.makeText(context, "$it. Sharing the list as text.", Toast.LENGTH_LONG).show() }
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "Tunes heard $label").putExtra(Intent.EXTRA_TEXT, shareText(entries, url, venue))
                context.startActivity(Intent.createChooser(send, "Share tune list"))
            }
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
        Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Foreground) }
            Text("History", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(12.dp))
        if (all.isEmpty()) {
            Box(
                Modifier.fillMaxWidth().height(120.dp).border(1.dp, Border, RoundedCornerShape(Radius)),
                contentAlignment = Alignment.Center,
            ) { Text("Identified tunes will appear here", style = MaterialTheme.typography.bodyMedium, color = MutedFg) }
            return
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            items(days, key = { it.first }) { (label, entries) ->
                Column {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        val pad = ButtonDefaults.TextButtonContentPadding
                        if (confirmClear == label) {
                            TextButton(onClick = { confirmClear = null }, contentPadding = pad) { Text("Keep", style = MaterialTheme.typography.labelMedium, color = MutedFg) }
                            TextButton(onClick = { onClearDay(entries); confirmClear = null }, contentPadding = pad) { Text("Clear day", style = MaterialTheme.typography.labelMedium, color = Destructive) }
                        } else {
                            Text(if (entries.size == 1) "1 tune" else "${entries.size} tunes", style = MaterialTheme.typography.bodySmall, color = MutedFg)
                            TextButton(onClick = { confirmClear = label }, contentPadding = pad) { Text("Clear", style = MaterialTheme.typography.labelMedium, color = MutedFg) }
                        }
                        IconButton(onClick = { sharing = label to entries }, Modifier.size(32.dp)) { Icon(Icons.Filled.Share, contentDescription = "Share $label", tint = MutedFg, modifier = Modifier.size(18.dp)) }
                    }
                    Card {
                        entries.forEachIndexed { i, e ->
                            val open = expanded == e.epochMillis
                            if (i > 0) HorizontalDivider(color = Border)
                            val type = danceStyle(e.dance)
                            Row(Modifier.fillMaxWidth().clickable { expanded = if (open) null else e.epochMillis }.height(IntrinsicSize.Min)) {
                                // Colour stripe per tune type, so a set of reels reads as one block.
                                Box(Modifier.width(3.dp).fillMaxHeight().padding(vertical = 10.dp).background(type?.second ?: Color.Transparent, CircleShape))
                                Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f).padding(vertical = 12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(e.name, style = MaterialTheme.typography.bodyLarge, maxLines = if (open) 3 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        listOfNotNull(e.tempo?.let { "$it bpm" }, timeFormat.format(Instant.ofEpochMilli(e.epochMillis).atZone(ZoneId.systemDefault()))).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall, color = MutedFg,
                                    )
                                }
                                if (open) {
                                    Spacer(Modifier.height(6.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (type != null) {
                                            Box(Modifier.size(20.dp).background(type.second, CircleShape), contentAlignment = Alignment.Center) {
                                                Text(type.first, style = MaterialTheme.typography.labelSmall, color = Background, fontWeight = FontWeight.Bold)
                                            }
                                            Spacer(Modifier.width(8.dp))
                                        }
                                        Text(
                                            listOfNotNull(e.dance?.replaceFirstChar(Char::titlecase), e.key, alsoKnownAs(e.aliases.filter { it != e.name })).joinToString(" · ").ifEmpty { "No other names" },
                                            style = MaterialTheme.typography.bodySmall, color = MutedFg,
                                        )
                                    }
                                    Text("Match %.2f · shift %+d · tuning %+.0f cents".format(e.score, e.shift, e.cents), style = MaterialTheme.typography.labelSmall, color = MutedFg)
                                    Spacer(Modifier.height(8.dp))
                                    TheSessionLink(e.tuneId)
                                }
                            }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Asks which thesession.org session the list was heard at before sharing; onPick(null) shares without one. */
@Composable
private fun SessionPicker(saved: Venue?, onDismiss: () -> Unit, onUnshare: (() -> Unit)? = null, onPick: (Venue?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    var query by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Venue>?>(emptyList()) } // null: thesession.org could not be reached
    var busy by remember { mutableStateOf(false) }
    fun look(lookup: suspend () -> List<Venue>?) { scope.launch { busy = true; found = lookup(); busy = false } }
    // Denied or no fix just leaves the list empty; the search box still works.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) look { Share.nearby(context) } }
    LaunchedEffect(Unit) { permission.launch(Manifest.permission.ACCESS_COARSE_LOCATION) }
    val search = { if (query.isNotBlank()) look { Share.search(query.trim()) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Which session?") },
        text = {
            Column {
                OutlinedTextField(
                    query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Town or venue") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { search() }),
                    trailingIcon = { TextButton(onClick = search) { Text("Search") } },
                )
                Spacer(Modifier.height(8.dp))
                val venues = (listOfNotNull(saved) + found.orEmpty()).distinct()
                Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                    venues.forEach { v -> TextButton(onClick = { onPick(v) }, Modifier.fillMaxWidth()) { Text(v.name, Modifier.fillMaxWidth(), color = Foreground) } }
                }
                when {
                    busy -> CircularProgressIndicator(Modifier.padding(8.dp).size(20.dp), strokeWidth = 2.dp)
                    found == null -> Text("Could not reach thesession.org", style = MaterialTheme.typography.bodySmall, color = MutedFg)
                    venues.isEmpty() -> Text("No sessions found. Search by town or venue.", style = MaterialTheme.typography.bodySmall, color = MutedFg)
                }
                TextButton(onClick = { uriHandler.openUri("https://thesession.org/sessions/new") }, contentPadding = ButtonDefaults.TextButtonContentPadding) {
                    Text("Not listed? Add it on thesession.org", style = MaterialTheme.typography.labelMedium, color = Primary)
                }
                // Only for a day this phone shared before: takes the page down, so the link sent earlier stops working.
                if (onUnshare != null) TextButton(onClick = onUnshare, contentPadding = ButtonDefaults.TextButtonContentPadding) {
                    Text("Remove the shared link", style = MaterialTheme.typography.labelMedium, color = Destructive)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(null) }) { Text("Share without session") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = MutedFg) } },
    )
}

/** Opens the tune on thesession.org; a duplicate-ID entry ("123|456") links the first. */
@Composable
private fun TheSessionLink(tuneId: String) {
    val uriHandler = LocalUriHandler.current
    val id = tuneId.substringBefore('|')
    Row(
        Modifier.clickable { uriHandler.openUri("https://thesession.org/tunes/$id") }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("View on thesession.org", style = MaterialTheme.typography.labelMedium, color = Primary)
        Spacer(Modifier.width(4.dp))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Primary, modifier = Modifier.size(16.dp))
    }
}
