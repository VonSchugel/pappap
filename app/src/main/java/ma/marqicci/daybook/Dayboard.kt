package ma.marqicci.daybook

import android.animation.ValueAnimator
import android.net.ConnectivityManager
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import org.threeten.bp.*
import kotlin.math.abs
import kotlin.math.roundToInt

enum class DisplayOption(val label: String, val initial: Boolean) {
    Outlook("Hourly forecast on Today", true),
    DayPlot("Agenda time chart", true),
    Compact("Compact agenda summaries", true),
    Motion("Animate charts", true),
    Direct("Connect to Open-Meteo", false)
}

val LocalDisplay = compositionLocalOf<Map<String, Boolean>> { emptyMap() }

@Composable fun DisplayOption.enabled() = LocalDisplay.current[name] ?: initial

@Composable fun DisplaySettings(b: Book, close: () -> Unit) {
    Sheet("Customize Today", close) {
        DisplayOption.values().filter { it != DisplayOption.Direct }.forEach { setting ->
            Toggle(setting.label, setting.enabled()) { b.put("display", "", setting.name, it.toString()) }
        }
        Rule()
        Heading("Forecast connection")
        ForecastConnection(b)
    }
}

@Composable fun ForecastConnection(b: Book) {
    Toggle(DisplayOption.Direct.label, DisplayOption.Direct.enabled()) {
        b.put("display", "", DisplayOption.Direct.name, it.toString())
    }
    Caption("Downloads the Mohammedia forecast directly for the selected date and time zone. Turn off to use published weather reports.")
}

@Composable fun JournalMeter(b: Book, date: String, color: Color, modifier: Modifier = Modifier) {
    LocalPages.current
    val marks = b.sections().map { b.get("draft", date, it.first).isNotBlank() }
    if (marks.isEmpty()) return
    val count = marks.count { it }
    val motion = DisplayOption.Motion.enabled() && ValueAnimator.areAnimatorsEnabled()
    Column(modifier.semantics { contentDescription = "$count of ${marks.size} journal sections written" },
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            marks.forEach { filled ->
                val alpha by animateFloatAsState(if (filled) 1f else .26f, if (motion) tween(250) else snap(), label = "Section written")
                Spacer(Modifier.weight(1f).height(4.dp).background(color.copy(alpha = alpha), RoundedCornerShape(2.dp)))
            }
        }
    }
}

@Composable fun DayPlot(items: List<AgendaItem>, now: LocalTime?, selectedTime: String?, motion: Boolean) {
    val counts = IntArray(24)
    for (item in items) {
        val time = runCatching { LocalTime.parse(item.time) }.getOrNull() ?: continue
        counts[time.hour]++
    }
    if (counts.all { it == 0 }) return
    val scale = counts.max().coerceAtLeast(2)
    val gold = Color(0xffffd388)
    val base = Color(0xff83a89a)
    val summary = counts.indices.filter { counts[it] > 0 }.joinToString { "${counts[it]} at ${it}h" }
    val selected = runCatching { LocalTime.parse(selectedTime) }.getOrNull()
    val focus by animateFloatAsState((selected?.hour ?: 0) + .5f,
        if (motion && ValueAnimator.areAnimatorsEnabled()) tween(260) else snap(), label = "Selected agenda hour")
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).semantics { contentDescription = "Agenda by hour. $summary" }) {
        Canvas(Modifier.fillMaxWidth().height(32.dp)) {
            val step = size.width / 24
            counts.forEachIndexed { i, count ->
                val height = if (count == 0) 2.dp.toPx() else size.height * count / scale
                drawRect(if (count == 0) base else gold, Offset((i + .15f) * step, size.height - height), Size(step * .70f, height))
            }
            if (now != null) {
                val x = size.width * now.toSecondOfDay() / 86400f
                drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), 1.5.dp.toPx())
            }
            if (selected != null) drawCircle(Color.White, 3.dp.toPx(), Offset(focus * step, 3.dp.toPx()))
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("0h", "6h", "12h", "18h", "24h").forEach { Text(it, color = Color(0xffd0dfd6), fontSize = 10.sp) }
        }
    }
}

@Composable fun Outlook(b: Book, day: LocalDate, report: JSONObject?, configure: () -> Unit) {
    LocalPages.current
    val direct = DisplayOption.Direct.enabled()
    val zone = ZoneId.of(b.prefs().getString("zone"))
    val today = LocalDate.now(zone)
    val canDownload = day >= today && day <= today.plusDays(6)
    val date = day.toString()
    val saved = b.get("forecast", date, zone.id)
    // A damaged cache must not make Today inaccessible. Keep the original row
    // until the provider returns a validated replacement for this day and zone.
    val cache = remember(direct, saved) {
        if (!direct || saved.isBlank()) null else try {
            JSONObject(saved)
        } catch (_: JSONException) {
            null
        }
    }
    val reportJson = report?.toString()
    val downloaded = remember(direct, saved, day) {
        if (direct) cache?.optJSONObject("hourly")?.let { forecastHours(it, day) }.orEmpty() else emptyList()
    }
    val useCache = downloaded.any { it.hasReading }
    val hours = remember(direct, downloaded, reportJson, day, zone.id) {
        when {
            useCache -> downloaded
            direct && (report?.optBoolean("demo") == true || report?.optString("zone") != zone.id) -> emptyList()
            else -> reportedHours(report, day)
        }
    }
    var refresh by remember(direct, day, zone) { mutableIntStateOf(0) }
    var loading by remember(direct, day, zone) { mutableStateOf(false) }
    var error by remember(direct, day, zone) { mutableStateOf("") }
    LaunchedEffect(direct, day, zone, refresh, canDownload) {
        if (!direct || !canDownload) return@LaunchedEffect
        val updated = runCatching { Instant.parse(cache?.optString("updated")) }.getOrNull()
        if (refresh == 0 && useCache && updated != null && updated.isAfter(Instant.now().minusSeconds(10800))) return@LaunchedEffect
        val blockedUntil = b.connection.getLong("forecast.retryAt",0L)
        if (blockedUntil > Instant.now().epochSecond) {
            error = forecastWaitMessage(blockedUntil,zone)
            return@LaunchedEffect
        }
        // A direct lookup requires a network. Avoid waiting for DNS while offline.
        val network = b.ctx.getSystemService(ConnectivityManager::class.java)
        if (network != null && network.activeNetwork == null) {
            error = if (useCache) "Offline. Showing the saved forecast."
                else "Offline. Reconnect to download the forecast."
            return@LaunchedEffect
        }
        loading = true
        error = ""
        try {
            val fresh = withContext(Dispatchers.IO) { OpenMeteo.download(day, zone.id) }
            b.put("forecast", date, zone.id, fresh.toString())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (limit: ForecastLimit) {
            val retryAt=Instant.now().epochSecond+limit.seconds
            b.connection.edit().putLong("forecast.retryAt",retryAt).apply()
            error=forecastWaitMessage(retryAt,zone)
        } catch (failure: Exception) {
            error = if (useCache) "Refresh failed. Showing the saved forecast." else "Couldn’t download this forecast."
        } finally {
            loading = false
        }
    }
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Eyebrow("Mohammedia")
                    Heading("Hourly outlook")
                }
                if (direct && canDownload) IconButton(enabled = !loading, onClick = { refresh++ }) {
                    Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_refresh), "Refresh forecast")
                }
            }
            if (error.isNotBlank()) Caption(error)
            if (hours.any { it.hasReading }) {
                val displayZone = if (useCache) zone else forecastZone(report, zone)
                val start = if (day == LocalDate.now(displayZone)) LocalTime.now(displayZone).hour else 8
                if (displayZone != zone) Caption("Forecast times use ${displayZone.id}, the time zone when this report was published.")
                key(day, direct, displayZone.id, useCache) { ForecastPlayer(hours, start, DisplayOption.Motion.enabled()) }
                val stamp = if (useCache) cache?.optString("updated") else report?.optString("updated")
                val fetched = runCatching { Instant.parse(stamp).atZone(displayZone) }.getOrNull()
                if (!direct && report?.optBoolean("demo") == true) Caption("Illustrative demo forecast")
                else {
                    val source = if (useCache) "Downloaded" else "Published"
                    val whenRead = fetched?.let { nice(it.toLocalDate(), "MMM d") + " · " + it.toLocalTime().withSecond(0).withNano(0) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { Caption(listOfNotNull(source, whenRead, displayZone.id).joinToString(" · ")) }
                        Web("Open-Meteo", "https://open-meteo.com/")
                    }
                }
            } else if (!loading && error.isEmpty()) {
                Caption(if (direct) "No saved forecast for this date. Downloads cover today and the next six days."
                    else "No hourly readings for this date.")
                if (!direct) Action("Forecast connection", configure)
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

private fun forecastWaitMessage(epoch:Long,zone:ZoneId):String {
    val retry=Instant.ofEpochSecond(epoch).atZone(zone)
    return "Open-Meteo is limiting requests. Try again after "+nice(retry.toLocalDate(),"MMM d")+" at "+retry.toLocalTime().withNano(0)
}

@Composable private fun ForecastPlayer(hours: List<ForecastHour>, start: Int, animate: Boolean) {
    var chosen by rememberSaveable { mutableIntStateOf(hours.indices.minBy { abs(hours[it].time.hour - start) }) }
    val index = chosen.coerceIn(hours.indices)
    var playing by remember { mutableStateOf(false) }
    val motion = animate && ValueAnimator.areAnimatorsEnabled()
    val lifecycle = (LocalContext.current as? ComponentActivity)?.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) playing = false }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    LaunchedEffect(playing, motion, hours) {
        if (playing && motion) {
            while (chosen < hours.lastIndex) {
                delay(1200)
                chosen++
            }
        }
        playing = false
    }
    CoastForecast(hours[index], motion)
    ForecastJumps(hours, index) { playing = false; chosen = it }
    TemperatureTrace(hours, index, motion) { playing = false; chosen = it }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        IconButton(enabled = index > 0, onClick = { playing = false; chosen = index - 1 }) {
            Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_back), "Previous hour")
        }
        if (motion && hours.size > 1) TextButton(onClick = {
            if (!playing && index == hours.lastIndex) chosen = 0
            playing = !playing
        }) { Text(if (playing) "Pause forecast" else "Play forecast") }
        IconButton(enabled = index < hours.lastIndex, onClick = { playing = false; chosen = index + 1 }) {
            Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_arrow), "Next hour")
        }
    }
}

@Composable private fun TemperatureTrace(hours: List<ForecastHour>, index: Int, motion: Boolean, select: (Int) -> Unit) {
    val accent = leaf
    val guide = muted.copy(alpha = .35f)
    val missing = muted
    val showRain = hours.any { it.rain != null }
    val numbers = hours.mapNotNull { it.celsius }
    val low = numbers.minOrNull() ?: 0.0
    val high = numbers.maxOrNull() ?: 0.0
    val first = hours.first().time.toSecondOfDay()
    val duration = (hours.last().time.toSecondOfDay() - first).coerceAtLeast(1)
    fun position(t: LocalTime) = (t.toSecondOfDay() - first).toFloat() / duration
    val cursor by animateFloatAsState(position(hours[index].time), if (motion) tween(250) else snap(), label = "Forecast time")
    val summary = if (numbers.isEmpty()) "No temperature readings" else "Temperature range ${low.roundToInt()} to ${high.roundToInt()} degrees Celsius"
    val choose by rememberUpdatedState(select)
    Canvas(Modifier.fillMaxWidth().height(48.dp).semantics {
        contentDescription = "$summary. Select forecast hour."
        stateDescription = hours[index].spokenReading()
        if (hours.size > 1) {
            progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..hours.lastIndex.toFloat(), hours.size - 2)
            setProgress { choose(it.roundToInt().coerceIn(hours.indices)); true }
        }
    }.pointerInput(hours) {
        detectTapGestures { hit ->
            val pad = 4.dp.toPx()
            val fraction = ((hit.x - pad) / (size.width - 2 * pad).coerceAtLeast(1f)).coerceIn(0f, 1f)
            choose(hours.indices.minBy { abs(position(hours[it].time) - fraction) })
        }
    }) {
        val pad = 4.dp.toPx()
        fun x(part: Float) = pad + (size.width - 2 * pad) * part
        fun y(value: Double) = if (low == high) size.height / 2 else
            (size.height - pad - (value - low) / (high - low) * (size.height - 2 * pad)).toFloat()
        drawLine(guide, Offset(pad, size.height - 1f), Offset(size.width - pad, size.height - 1f))
        val bar = ((size.width - 2 * pad) * 2400f / duration).coerceAtMost(11.dp.toPx())
        if (showRain) hours.forEach { hour ->
            val probability = hour.rain
            if (probability == null) {
                val cx = x(position(hour.time))
                val half = minOf(bar / 2, 3.dp.toPx())
                drawLine(missing, Offset(cx - half, size.height - pad),
                    Offset(cx + half, size.height - pad), 2.dp.toPx(), StrokeCap.Round)
                return@forEach
            }
            val h = size.height * probability / 100f
            drawRect(Color(0xff539bb5).copy(alpha = .42f),
                Offset(x(position(hour.time)) - bar/2, size.height - h), Size(bar, h))
        }
        hours.forEachIndexed { i, hour ->
            val value = hour.celsius ?: return@forEachIndexed
            val point = Offset(x(position(hour.time)), y(value))
            val prev = hours.getOrNull(i - 1)
            if (prev?.celsius != null && hour.time.toSecondOfDay() - prev.time.toSecondOfDay() == 3600) {
                drawLine(accent, Offset(x(position(prev.time)), y(prev.celsius)), point, 2.dp.toPx(), StrokeCap.Round)
            }
            drawCircle(accent, 1.8.dp.toPx(), point)
        }
        drawLine(accent, Offset(x(cursor), 0f), Offset(x(cursor), size.height), 1.dp.toPx())
        hours[index].celsius?.let { drawCircle(accent, 4.dp.toPx(), Offset(x(position(hours[index].time)), y(it))) }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Caption(hours.first().time.toString())
        if (numbers.isNotEmpty()) Caption("Low ${low.roundToInt()}° · High ${high.roundToInt()}°")
        if (hours.size > 1) Caption(hours.last().time.toString())
    }
}
