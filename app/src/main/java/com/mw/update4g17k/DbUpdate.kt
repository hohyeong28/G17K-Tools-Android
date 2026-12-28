package com.mw.update4g17k

internal fun isFitmadeY(name: String) = name.trim().equals("FITMADE-Y", ignoreCase = true)

internal fun releaseComparisonMessage(watch: Long, phone: Long): String {
    require(watch in 1L..0xffffffffL && phone in 1L..0xffffffffL) { "릴리즈 번호 오류" }
    val result = when {
        watch == phone -> "최신 버전의 DB 입니다."
        watch < phone -> "새로운 DB가 있습니다.\n업데이트가 필요합니다."
        else -> "워치 DB가 더 최신입니다. 다운그레이드를 차단했습니다."
    }
    return "워치 릴리즈  $watch\n" +
        "스마트폰 릴리즈  $phone\n\n$result"
}

internal data class CourseUpdate(
    val id: Long, val country: String, val name: String, val version: Int,
    val path: String, val size: Long, val sha256: String
)

internal data class PhoneDb(val release: Int, val courses: List<CourseUpdate>, val components: Int = 6)
