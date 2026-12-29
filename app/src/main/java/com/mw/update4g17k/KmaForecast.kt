package com.mw.update4g17k

import com.google.gson.JsonObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

internal const val HOUR_MS = 3_600_000L
internal const val DAY_MS = HOUR_MS * 24
internal fun kstDay(ms: Long) = (ms + 9 * HOUR_MS) / DAY_MS
internal fun midnight(day: Long) = day * DAY_MS - 9 * HOUR_MS
internal fun kst(ms: Long, pattern: String) =
    SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("Asia/Seoul") }.format(Date(ms))

// Most recent issue, accounting for the normal delay before publication. KST has no DST.
internal fun issue(now: Long, firstHour: Int, stepHours: Int, lagMinutes: Int): Long {
    val zero = midnight(kstDay(now)) + firstHour * HOUR_MS
    val adjusted = now - lagMinutes * 60000L
    return zero + ((adjusted + DAY_MS - zero) / (stepHours * HOUR_MS)) * (stepHours * HOUR_MS) - DAY_MS
}

internal data class WeatherDay(
    val low: Int, val high: Int, val code: Int, val temperature: Int = ((low + high) / 2.0).roundToInt(),
    val humidity: Int? = null, val wind: Int? = null, val rain: Int? = null,
    val uv: Int? = null, val visibility: Int? = null
)

internal data class WeatherReport(val point: WeatherPoint, val city: String, val acquired: Long,
                                  val current: WeatherDay, val days: List<WeatherDay?>,
                                  val mediumDays: Set<Int> = emptySet(),
                                  val reusedDays: Set<Int> = emptySet(),
                                  val reusedFields: List<String> = emptyList(),
                                  val mediumGaps: Map<Int, String> = emptyMap()) {
    fun usable(at: Long, here: WeatherPoint, maxAge: Long) =
        kstDay(at) == kstDay(acquired) && at - acquired in 0L until maxAge &&
            point.grid() == here.grid() && point.district == here.district
}

internal fun JsonObject.field(name: String): String? =
    get(name)?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() }
internal fun JsonObject.number(name: String, range: IntRange): Int? =
    field(name)?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= range.first && it <= range.last }?.roundToInt()

private fun Double?.temp(): Int? = this?.takeIf { it in -60.0..60.0 }?.roundToInt()

// KMA PTY and SKY are not G17K icon indices.
internal fun weatherIcon(pty: Int?, sky: Int?, lightning: Boolean = false): Int = when {
    lightning -> if (pty != null && pty > 0) 6 else 5
    pty == 2 || pty == 6 -> 18
    pty == 3 || pty == 7 -> 8
    pty == 5 -> 13
    pty == 1 || pty == 4 -> 4
    sky == 1 -> 1
    sky == 2 || sky == 3 -> 2
    sky == 4 -> 3
    else -> 0
}

private fun landIcon(label: String): Int = when {
    "비" in label && "눈" in label -> 18
    "눈" in label -> 8
    "비" in label || "소나기" in label -> 4
    "흐" in label -> 3
    "구름" in label -> 2
    "맑" in label -> 1
    else -> 0
}

private fun strongest(icons: List<Int>): Int {
    val priority = listOf(6, 5, 18, 8, 4, 13)
    return priority.firstOrNull { it in icons }
        ?: icons.filter { it != 0 }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: 0
}

internal fun midForecast(ta: JsonObject, sky: JsonObject, offset: Int,
                         missing: (String) -> Unit = {}): WeatherDay? {
    val low = ta.number("taMin$offset", -60..60)
    val high = ta.number("taMax$offset", -60..60)
    val icon = strongest(listOf("Am", "Pm", "").map { landIcon(sky.field("wf$offset$it").orEmpty()) })
    if (low == null || high == null || low > high || icon == 0) {
        val fields = listOfNotNull(
            "최저기온".takeIf { low == null },
            "최고기온".takeIf { high == null },
            "기온 범위".takeIf { low != null && high != null && low > high },
            "날씨".takeIf { icon == 0 }
        )
        missing("중기 ${fields.joinToString("·")} 누락 또는 오류")
        return null
    }
    return WeatherDay(low, high, icon)
}

internal fun uvByDay(data: JsonObject, base: Long, day: Long): Int? {
    val time = data.field("date")?.takeIf { it.length == 10 && it.all(Char::isDigit) }
    val start = if (time == null) base else runCatching {
        SimpleDateFormat("yyyyMMddHH", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Seoul")
            isLenient = false
        }.parse(time)!!.time
    }.getOrNull() ?: return null
    return (0..75 step 3).filter { kstDay(start + it * HOUR_MS) == day }
        .mapNotNull { data.number("h$it", 0..25) }.maxOrNull()
}

private class Hourly(val at: String) {
    val values = HashMap<String, Double>()
    fun icon() = weatherIcon(values["PTY"]?.toInt(), values["SKY"]?.toInt(), (values["LGT"] ?: 0.0) > 0)
}

// Forecast slots are keyed by target date, never by array position relative to the query time.
internal class KmaForecast(private val now: Long, private val missing: (String) -> Unit = {}) {
    private val hours = sortedMapOf<String, Hourly>()
    private val current = HashMap<String, Double>()
    private val today = kst(now, "yyyyMMdd")

    fun observation(rows: List<JsonObject>) {
        for (row in rows) {
            val cat = row.field("category") ?: continue
            val value = row.field("obsrValue")?.toDoubleOrNull() ?: continue
            if (value.isFinite()) current[cat] = value
        }
    }

    fun forecast(rows: List<JsonObject>, onlyToday: Boolean = false) {
        for (row in rows) {
            val date = row.field("fcstDate") ?: continue
            val time = row.field("fcstTime") ?: continue
            if (date.length != 8 || time.length != 4 || (onlyToday && today != date)) continue
            val category = row.field("category") ?: continue
            val value = row.field("fcstValue")?.toDoubleOrNull() ?: continue
            if (!value.isFinite() || value <= -90) continue
            val hour = hours.getOrPut(date + time) { Hourly(date + time) }
            if (!onlyToday || category !in hour.values) hour.values[category] = value
        }
    }

    fun needsEarlierIssue() = listOf("TMN", "TMX").any { category ->
        hours.values.none { it.at.startsWith(today) && it.values[category].temp() != null }
    }

    fun daily(index: Int): WeatherDay? {
        val day = kst(now + DAY_MS * index, "yyyyMMdd")
        val slots = hours.values.filter { it.at.startsWith(day) }
        val temps = slots.mapNotNull { it.values["TMP"].temp() }
        val range = temps.takeIf { it.size >= 6 }
        val min = slots.firstNotNullOfOrNull { it.values["TMN"].temp() } ?: range?.minOrNull()
        val max = slots.firstNotNullOfOrNull { it.values["TMX"].temp() } ?: range?.maxOrNull()
        val icon = strongest(slots.map { it.icon() })
        if (min == null || max == null || min > max || icon == 0) {
            if (index == 0) missing(listOfNotNull(
                "오늘 최저기온".takeIf { min == null },
                "오늘 최고기온".takeIf { max == null },
                "오늘 기온 범위 오류".takeIf { min != null && max != null && min > max },
                "오늘 날씨".takeIf { icon == 0 }
            ).joinToString())
            return null
        }
        val noon = slots.minByOrNull { kotlin.math.abs((it.at.takeLast(4).toIntOrNull() ?: 0) - 1200) }?.values
        return WeatherDay(min, max, icon, noon?.get("TMP").temp() ?: ((min + max) / 2.0).roundToInt(),
            noon?.get("REH")?.takeIf { it in 0.0..100.0 }?.roundToInt(),
            noon?.get("WSD")?.takeIf { it in 0.0..70.0 }?.let { (it * 3.6).roundToInt() })
    }

    fun current(range: WeatherDay?, visibility: Int?, uv: Int?): WeatherDay? {
        val temp = current["T1H"].temp()
        val relative = current["REH"]?.takeIf { it in 0.0..100.0 }?.roundToInt()
        val speed = current["WSD"]?.takeIf { it in 0.0..70.0 }
        val rain = current["RN1"]?.takeIf { it in 0.0..1500.0 }?.roundToInt()
        val slot = kst(now, "yyyyMMddHH") + "00"
        val sky = hours.values.firstOrNull { it.at >= slot && it.values["SKY"] != null }?.values
        val icon = weatherIcon(current["PTY"]?.toInt(), sky?.get("SKY")?.toInt(),
            (sky?.get("LGT") ?: 0.0) > 0)
        if (temp == null || relative == null || speed == null || icon == 0 || range == null) {
            missing(listOfNotNull(
                "현재 기온".takeIf { temp == null },
                "습도".takeIf { relative == null },
                "풍속".takeIf { speed == null },
                "현재 날씨".takeIf { icon == 0 },
                "오늘 예보".takeIf { range == null }
            ).joinToString())
            return null
        }
        return WeatherDay(minOf(range.low, temp), maxOf(range.high, temp), icon, temp,
            relative, (speed * 3.6).roundToInt(), rain, uv, visibility)
    }
}
