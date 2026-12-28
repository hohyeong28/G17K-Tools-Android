package com.mw.update4g17k

import java.text.Collator
import java.util.Locale

internal data class ClubArea(val country: String, val region: String = "")

private val korea = listOf("경기·수도권", "강원권", "충청권", "경상권", "전라·제주권")
private val japan = listOf("홋카이도", "도호쿠", "간토", "주부·호쿠리쿠", "간사이", "주고쿠", "시코쿠", "규슈·오키나와")
private val sea = listOf("말레이시아", "인도네시아", "필리핀", "싱가포르", "태국", "베트남",
    "미얀마", "브루나이", "캄보디아", "라오스")

internal fun clubArea(id: Long): ClubArea {
    val digits = id.toString()
    val prefix = digits.take(4).toInt()
    return when (digits.take(2)) {
        "82" -> ClubArea("대한민국", korea.getOrNull(digits.take(3).toInt() - 821) ?: "기타")
        "81" -> ClubArea("일본", japan.getOrNull(prefix - 8101) ?: "기타")
        "89" -> ClubArea(sea.getOrNull(prefix - 8901) ?: "동남아 기타")
        else -> ClubArea("기타")
    }
}

internal data class ClubRow(val id: Long, val name: String, val area: ClubArea = clubArea(id)) {
    val location = listOf(area.country, area.region).filter { it.isNotEmpty() }.joinToString(" · ")
}

internal class ClubDirectory(db: PhoneDb) {
    val release = db.release
    private val collator = Collator.getInstance(Locale.KOREAN).apply { strength = Collator.SECONDARY }
    private val rows = db.courses.map { ClubRow(it.id, it.name) }
        .sortedWith(compareBy<ClubRow, String>(collator) { it.name }.thenBy { it.id })
    val countries = rows.map { it.area.country }.distinct().sortedWith(collator)
    fun regions(country: String) = rows.filter { it.area.country == country }
        .map { it.area.region }.filter { it.isNotEmpty() }.distinct().sortedWith(collator)

    fun search(country: String, region: String, query: String): List<ClubRow> {
        val term = query.trim()
        return rows.filter {
            (country.isEmpty() || it.area.country == country) &&
                (region.isEmpty() || it.area.region == region) &&
                it.name.contains(term, ignoreCase = true)
        }
    }
}
