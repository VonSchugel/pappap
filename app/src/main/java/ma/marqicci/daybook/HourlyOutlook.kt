package ma.marqicci.daybook

import android.net.Uri
import org.json.JSONObject
import org.threeten.bp.Instant
import org.threeten.bp.LocalDate
import org.threeten.bp.LocalDateTime
import org.threeten.bp.LocalTime
import org.threeten.bp.ZoneId
import java.net.HttpURLConnection
import java.net.URL

data class ForecastHour(
    val time: LocalTime, val celsius: Double?, val rain: Int?,
    val gust: Double? = null, val uv: Double? = null, val daylight: Boolean? = null
) {
    val hasReading get() = celsius != null || rain != null || gust != null || uv != null
}

data class ForecastCue(val index: Int, val label: String, val icon: Int)

// Published wall times belong to the zone used for the report, even after a settings change.
fun forecastZone(report: JSONObject?, current: ZoneId): ZoneId {
    val id = report?.optString("zone").orEmpty()
    return if (id.isBlank() || report?.optBoolean("demo") == true) current
        else runCatching { ZoneId.of(id) }.getOrDefault(current)
}

// First qualifying samples in the selected day, never interpolate across missing hours.
fun forecastCues(hours: List<ForecastHour>) = listOf(
    ForecastCue(hours.indexOfFirst { (it.rain ?: -1) >= 50 }, "Rain ≥50%", R.drawable.ic_rain),
    ForecastCue(hours.indexOfFirst { (it.gust ?: -1.0) >= 35 }, "Gust ≥35 km/h", R.drawable.ic_gust),
    ForecastCue(hours.indexOfFirst { (it.uv ?: -1.0) >= 3 }, "UV ≥3", R.drawable.ic_sun)
).filter { it.index >= 0 }.sortedBy { it.index }

private fun JSONObject.numberAt(key: String, i: Int): Double? =
    (optJSONArray(key)?.opt(i) as? Number)?.toDouble()?.takeIf { it.isFinite() }

fun forecastHours(hourly: JSONObject, day: LocalDate): List<ForecastHour> {
    val times = hourly.optJSONArray("time") ?: return emptyList()
    return (0 until times.length()).mapNotNull { i ->
        val stamp = runCatching { LocalDateTime.parse(times.optString(i)) }.getOrNull() ?: return@mapNotNull null
        if (stamp.toLocalDate() != day) return@mapNotNull null
        val rain = hourly.numberAt("precipitation_probability", i)?.takeIf { it in 0.0..100.0 }
        ForecastHour(stamp.toLocalTime(), hourly.numberAt("temperature_2m", i), rain?.toInt(),
            hourly.numberAt("wind_gusts_10m", i)?.takeIf { it >= 0 },
            hourly.numberAt("uv_index", i)?.takeIf { it >= 0 },
            when (hourly.numberAt("is_day", i)) { 0.0 -> false; 1.0 -> true; else -> null })
    }.sortedBy { it.time }
}

// Published editions from earlier servers and existing demo notebooks store formatted readings.
private val oldHour = Regex("""^(\d{2}:\d{2})\s+(?:(-?\d+(?:\.\d+)?)°C|unknown)\s+· feels """)
private val oldRain = Regex("""(?m)^Rain (\d+)%""")
private val oldGust = Regex("""\bgust (\d+(?:\.\d+)?)""")
private val oldUv = Regex("""\bUV (\d+(?:\.\d+)?)""")
private val oldLight = Regex("""Sunrise (?:\d{4}-\d\d-\d\dT)?(\d\d:\d\d).*Sunset (?:\d{4}-\d\d-\d\dT)?(\d\d:\d\d)""")

fun reportedHours(report: JSONObject?, day: LocalDate): List<ForecastHour> {
    if (report == null) return emptyList()
    report.optJSONObject("hourly")?.let { return forecastHours(it, day) }
    val blocks = report.arr("blocks").objects()
    val block = blocks.firstOrNull { it.optString("title") == "Hourly forecast" }
    val light = blocks.firstOrNull { it.optString("title").startsWith("Daylight") }
        ?.arr("lines")?.optString(0)?.let { oldLight.find(it) }?.groupValues
    return block?.arr("lines")?.texts().orEmpty().mapNotNull { line ->
        val match = oldHour.find(line) ?: return@mapNotNull null
        val time = runCatching { LocalTime.parse(match.groupValues[1]) }.getOrNull() ?: return@mapNotNull null
        val rain = oldRain.find(line)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..100 }
        ForecastHour(time, match.groupValues[2].toDoubleOrNull(), rain,
            oldGust.find(line)?.groupValues?.get(1)?.toDoubleOrNull(),
            oldUv.find(line)?.groupValues?.get(1)?.toDoubleOrNull(),
            light?.let { time.toString() >= it[1] && time.toString() < it[2] })
    }.sortedBy { it.time }
}

class ForecastLimit(val seconds: Long) : Exception()

object OpenMeteo {
    fun url(day: LocalDate, zone: String): URL = URL(Uri.parse("https://api.open-meteo.com/v1/forecast")
        .buildUpon().appendQueryParameter("latitude", "33.69").appendQueryParameter("longitude", "-7.38")
        .appendQueryParameter("timezone", zone)
        .appendQueryParameter("hourly", "temperature_2m,precipitation_probability,wind_gusts_10m,uv_index,is_day")
        .appendQueryParameter("start_date", day.toString()).appendQueryParameter("end_date", day.toString())
        .build().toString())

    fun download(day: LocalDate, zone: String): JSONObject {
        val connection = url(day, zone).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8000
            connection.readTimeout = 10000
            connection.instanceFollowRedirects = false
            if (connection.responseCode == 429) {
                val seconds = connection.getHeaderField("Retry-After")?.toLongOrNull() ?: 900L
                throw ForecastLimit(seconds.coerceIn(60L,86400L))
            }
            if (connection.responseCode !in 200..299) error("Open-Meteo returned HTTP ${connection.responseCode}.")
            val raw = connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
            val hourly = raw.getJSONObject("hourly")
            require(forecastHours(hourly, day).any { it.hasReading }) {
                "No forecast readings for this date."
            }
            return JSONObject().put("hourly", hourly).put("updated", Instant.now().toString())
        } finally {
            connection.disconnect()
        }
    }
}
