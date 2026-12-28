package com.mw.update4g17k

import com.mw.update4g17k.WeatherWire.DAY_SIZE
import com.mw.update4g17k.WeatherWire.HEADER_SIZE

// Read both the numeric values and the absence bits from the submitted packets.
private const val WATCH_DAYS = 5

private fun ByteArray.u8(at: Int) = this[at].toInt() and 0xff
private fun ByteArray.u16(at: Int) = u8(at) or (u8(at + 1) shl 8)

private fun iconLabel(code: Int): String {
    val label = when (code) {
        1 -> "맑음"
        2 -> "구름 많음"
        3 -> "흐림"
        4 -> "비"
        5 -> "번개"
        6 -> "뇌우"
        8 -> "눈"
        13 -> "이슬비"
        18 -> "비 또는 눈"
        else -> "기타"
    }
    return "$label($code)"
}

internal fun WeatherPackets.logDetails(report: WeatherReport): String {
    val missing = mutableListOf<String>()
    fun ByteArray.field(label: String, flag: Int, value: Int, unit: String): String {
        if ((u8(HEADER_SIZE + DAY_SIZE - 1) and flag) == 0) return "$label $value$unit"
        missing.add(label)
        return "$label 누락(미수신 표시)"
    }

    val at = HEADER_SIZE
    val city = String(realtime, 6, at - 6, Charsets.UTF_8).substringBefore('\u0000')
    // G17K reads today's UV and precipitation from day 1 and visibility from realtime.
    val rain = forecast.field("1시간 강수량", WeatherWire.NO_RAIN, forecast.u16(at + 9), " mm")
    val uv = forecast.field("자외선지수", WeatherWire.NO_UV, forecast.u8(at + 8), "")
    val visibility = realtime.field("가시거리", WeatherWire.NO_VISIBILITY, realtime.u8(at + 7), " km")
    val humidity = realtime.field("습도", WeatherWire.NO_HUMIDITY, realtime.u8(at + 6), "%")
    val wind = realtime.field("풍속", WeatherWire.NO_WIND, realtime.u8(at + 5), " km/h")
    val count = report.days.count { it != null }
    val visible = report.days.take(WATCH_DAYS).count { it != null }

    return buildString {
        appendLine("$city · ${kst(report.acquired, "MM/dd HH:mm")} KST 조회 · 워치 응답 2/2")
        appendLine("현재 ${realtime[at]}°C · ${iconLabel(realtime.u16(at + 3))}")
        appendLine("$humidity · $wind · $rain")
        appendLine("$uv · $visibility")
        appendLine("예보 $count/7일 · 워치 표시 대상 $visible/${WATCH_DAYS}일 · 최저~최고")
        report.days.forEachIndexed { index, day ->
            val date = kst(report.acquired + index * DAY_MS, "MM/dd")
            val pos = at + DAY_SIZE * index
            if (day == null) {
                missing.add("$date 예보")
                appendLine("  $date  예보 누락(빈 값 전송)")
            } else {
                val low = forecast[pos + 2].toInt()
                val high = forecast[pos + 1].toInt()
                val source = when {
                    index == 0 -> "오늘"
                    index in report.reusedDays -> "이전값"
                    index in report.mediumDays -> "중기"
                    else -> "단기"
                }
                appendLine("  $date  $low~$high°C · ${iconLabel(forecast.u16(pos + 3))} · $source")
            }
        }
        report.mediumGaps.entries.groupBy({ it.value }, { it.key }).forEach { (reason, indices) ->
            val dates = indices.sorted().joinToString { kst(report.acquired + it * DAY_MS, "MM/dd") }
            appendLine("$reason · $dates")
        }
        if (report.reusedFields.isNotEmpty()) appendLine("이전값 사용 · ${report.reusedFields.joinToString()}")
        append(if (missing.isEmpty()) "누락 없음" else "누락 · ${missing.joinToString()}")
    }
}
