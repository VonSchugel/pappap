package ma.marqicci.daybook

import android.net.Uri
import org.json.JSONObject
import org.threeten.bp.Instant
import org.threeten.bp.LocalDate
import org.threeten.bp.LocalDateTime
import org.threeten.bp.LocalTime
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

data class ForecastHour(val time: LocalTime, val celsius: Double?, val rain: Int?)

private fun JSONObject.numberAt(key: String, i: Int): Double? =
    (optJSONArray(key)?.opt(i) as? Number)?.toDouble()?.takeIf { it.isFinite() }

fun forecastHours(hourly: JSONObject, day: LocalDate): List<ForecastHour> {
    val times = hourly.optJSONArray("time") ?: return emptyList()
    return (0 until times.length()).mapNotNull { i ->
        val stamp = runCatching { LocalDateTime.parse(times.optString(i)) }.getOrNull() ?: return@mapNotNull null
        if (stamp.toLocalDate() != day) return@mapNotNull null
        val rain = hourly.numberAt("precipitation_probability", i)?.takeIf { it in 0.0..100.0 }
        ForecastHour(stamp.toLocalTime(), hourly.numberAt("temperature_2m", i), rain?.roundToInt())
    }.sortedBy { it.time }
}

// Published editions from earlier servers and existing demo notebooks store formatted readings.
private val oldHour = Regex("""^(\d{2}:\d{2})\s+(?:(-?\d+(?:\.\d+)?)°C|unknown)\s+· feels """)
private val oldRain = Regex("""(?m)^Rain (\d+)%""")

fun reportedHours(report: JSONObject?, day: LocalDate): List<ForecastHour> {
    if (report == null) return emptyList()
    report.optJSONObject("hourly")?.let { return forecastHours(it, day) }
    val block = report.arr("blocks").objects().firstOrNull { it.optString("title") == "Hourly forecast" }
    return block?.arr("lines")?.texts().orEmpty().mapNotNull { line ->
        val match = oldHour.find(line) ?: return@mapNotNull null
        val time = runCatching { LocalTime.parse(match.groupValues[1]) }.getOrNull() ?: return@mapNotNull null
        val rain = oldRain.find(line)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..100 }
        ForecastHour(time, match.groupValues[2].toDoubleOrNull(), rain)
    }.sortedBy { it.time }
}

object OpenMeteo {
    fun url(day: LocalDate, zone: String): URL = URL(Uri.parse("https://api.open-meteo.com/v1/forecast")
        .buildUpon().appendQueryParameter("latitude", "33.69").appendQueryParameter("longitude", "-7.38")
        .appendQueryParameter("timezone", zone).appendQueryParameter("hourly", "temperature_2m,precipitation_probability")
        .appendQueryParameter("start_date", day.toString()).appendQueryParameter("end_date", day.toString())
        .build().toString())

    fun download(day: LocalDate, zone: String): JSONObject {
        val connection = url(day, zone).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8000
            connection.readTimeout = 10000
            connection.instanceFollowRedirects = false
            if (connection.responseCode !in 200..299) error("Open-Meteo returned HTTP ${connection.responseCode}.")
            val raw = connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
            val hourly = raw.getJSONObject("hourly")
            require(forecastHours(hourly, day).any { it.celsius != null || it.rain != null }) {
                "No forecast readings for this date."
            }
            return JSONObject().put("hourly", hourly).put("updated", Instant.now().toString())
        } finally {
            connection.disconnect()
        }
    }
}
