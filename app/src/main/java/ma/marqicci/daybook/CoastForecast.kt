package ma.marqicci.daybook

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import java.util.Locale
import kotlin.math.roundToInt

private fun Double.reading() = String.format(Locale.ROOT, "%.1f", this).removeSuffix(".0")

fun ForecastHour.spokenReading() = listOf(
    time.toString(),
    celsius?.let { "${it.roundToInt()} degrees Celsius" } ?: "Temperature unavailable",
    rain?.let { "Rain $it%" } ?: "Rain unavailable",
    gust?.let { "Gust ${it.reading()} km/h" } ?: "Gust unavailable",
    uv?.let { "UV ${it.reading()}" } ?: "UV unavailable"
).joinToString(", ")

@Composable fun CoastForecast(hour: ForecastHour, motion: Boolean) {
    val wet = (hour.rain ?: 0) / 100f
    val sky = when (hour.daylight) {
        true -> Color(0xff16898b)
        false -> Color(0xff262f60)
        null -> Color(0xff476d74)
    }
    val horizon = when (hour.daylight) {
        true -> Color(0xffffce88)
        false -> Color(0xff706896)
        null -> Color(0xff98babe)
    }
    val top by animateColorAsState(if (hour.rain == null) Color(0xff435865) else lerp(sky, Color(0xff364864), wet),
        if (motion) tween(500) else snap(), label = "Sky")
    val bottom by animateColorAsState(if (hour.rain == null) Color(0xff9aafb5) else lerp(horizon, Color(0xff7da6b4), wet),
        if (motion) tween(500) else snap(), label = "Horizon")
    val hourPart by animateFloatAsState(hour.time.toSecondOfDay() / 86400f,
        if (motion) tween(500) else snap(), label = "Time of day")
    // A short sweep when the hour changes. No perpetual animation on an idle page.
    val sweep = remember { Animatable(1f) }
    LaunchedEffect(hour, motion) {
        if (motion) {
            sweep.snapTo(0f)
            sweep.animateTo(1f, tween(950))
        } else sweep.snapTo(1f)
    }
    val phase = when (hour.daylight) { true -> "Daylight"; false -> "Night"; null -> "Forecast" }
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xff102e3d))) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val r = minOf(w * .059f, h * .14f)
            val travel = sweep.value
            val wind = ((hour.gust ?: 0.0) / 60).toFloat().coerceIn(0f, 1f)
            drawRect(Brush.verticalGradient(listOf(top, bottom), endY = h * .73f))
            val sun = Offset(w * (.61f + .15f * hourPart), h * (.24f + .41f * kotlin.math.abs(hourPart - .5f)))
            if (hour.daylight == false) {
                repeat(13) { i ->
                    drawCircle(Color.White.copy(alpha=.68f), .8.dp.toPx(),
                        Offset(w * (.48f + (i * 17 % 50) / 100f), h * (.06f + (i * 31 % 40) / 100f)))
                }
            }
            if (hour.daylight != null) {
                val gold = if (hour.daylight) Color(0xffffdfa1) else Color(0xfffff5d8)
                drawCircle(gold.copy(alpha=.13f), 1.85f*r, sun)
                drawCircle(gold.copy(alpha=.23f), 1.35f*r, sun)
                drawCircle(gold, r, sun)
                if (!hour.daylight) drawCircle(top, r*.82f, sun + Offset(.39f*r, -.28f*r))
            }
            // The slant and density of the strokes encode gusts and precipitation probability.
            repeat((wet * 35).roundToInt()) { i ->
                val x = w * (.46f + (i * 37 % 59)/100f - wind * travel * .06f)
                val y = h * ((i * .271f + travel * .56f) % .65f)
                drawLine(Color.White.copy(alpha=.52f), Offset(x,y),
                    Offset(x-r*(.13f+.22f*wind), y+r*.47f), 1.dp.toPx(), StrokeCap.Round)
            }
            if (hour.gust != null) repeat((wind * 5f).roundToInt()) { i ->
                val x = w * (.49f + (i*13%30)/100f + travel*.12f*wind)
                val y = h*(.44f+i*.045f)
                drawLine(Color.White.copy(alpha=.67f),Offset(x,y),Offset(x+r*(.7f+wind),y),
                    1.dp.toPx(), StrokeCap.Round)
            }
            val sea = Color(0xff174f61)
            drawRect(sea, Offset(0f,h*.68f), Size(w,h*.32f))
            repeat(6) { i ->
                val y = h*(.71f+i*.055f)
                val shift = travel*w*.035f
                val path = Path().apply {
                    moveTo(w*.35f,y)
                    cubicTo(w*.56f+shift,y-h*.09f,w*.67f+shift,y+h*.09f,w*.81f,y)
                    cubicTo(w*.89f,y-h*.04f,w*.95f,y-h*.03f,w*1.08f,y+h*.05f)
                }
                drawPath(path, Color(0xff98e8dc).copy(alpha=.64f-.065f*i),style=Stroke(1.dp.toPx()))
            }
            // A headland and a small white lighthouse anchor the horizon.
            val rock = Color(0xff0f3443)
            val tower = Offset(w*.86f,h*.65f)
            drawPath(Path().apply {
                moveTo(w*.70f,h*.77f)
                lineTo(w*.84f,h*.62f)
                lineTo(w*.9f,h*.64f)
                lineTo(w,h*.57f)
                lineTo(w,h*.77f)
                close()
            }, rock)
            drawPath(Path().apply {
                moveTo(tower.x-r*.31f,tower.y)
                lineTo(tower.x-r*.19f,tower.y-r*1.19f)
                lineTo(tower.x+r*.19f,tower.y-r*1.19f)
                lineTo(tower.x+r*.31f,tower.y)
                close()
            }, Color(0xfffff2d7))
            drawRect(rock, tower-Offset(r*.31f,r*1.43f), Size(r*.62f,r*.3f))
            drawCircle(Color(0xffffb55c), r*.12f, tower-Offset(0f,r*1.28f))
            drawRect(Brush.horizontalGradient(0f to Color(0xff0b2837), .45f to Color(0xf00b2837),
                .72f to Color.Transparent))
        }
        Column(Modifier.fillMaxWidth(.60f).padding(start=14.dp,top=13.dp,bottom=13.dp),
            verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Eyebrow("$phase · ${hour.time}", Color(0xffbfece8))
            Text(hour.celsius?.roundToInt()?.let { "$it°C" } ?: "—", color=Color.White,
                fontFamily=FontFamily.Serif, fontSize=38.sp, lineHeight=42.sp)
            Text(hour.rain?.let { "Rain $it%" } ?: "Rain unavailable", color=Color.White, fontSize=14.sp)
            val extra = listOfNotNull(hour.gust?.let { "Gust ${it.reading()} km/h" },
                hour.uv?.let { "UV ${it.reading()}" })
            if (extra.isNotEmpty()) Text(extra.joinToString(" · "), color=Color(0xffdaeeef),
                fontSize=12.sp, lineHeight=16.sp)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun ForecastJumps(hours: List<ForecastHour>, index: Int, select: (Int) -> Unit) {
    val cues = remember(hours) { forecastCues(hours) }
    if (cues.isNotEmpty()) {
        Caption("First hour at each threshold")
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            cues.forEach { cue ->
                val time = hours[cue.index].time
                FilterChip(selected=index==cue.index, onClick={select(cue.index)},
                    leadingIcon={ Mark(cue.icon, Modifier.size(16.dp)) },
                    label={Text("${cue.label} · $time", fontSize=12.sp)},
                    modifier=Modifier.semantics { contentDescription="Jump to ${cue.label} at $time" })
            }
        }
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        if (hours.any { it.celsius != null }) Caption("Line · °C")
        if (hours.any { it.rain != null }) Caption("Bars · rain chance")
        if (hours.any { it.rain != null } && hours.any { it.rain == null }) Caption("Dash · rain unavailable")
    }
}
