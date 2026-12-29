package com.mw.update4g17k

import kotlin.math.*

// The API asks for different spatial units for village, medium-range, UV and ASOS.
internal data class WeatherPoint @JvmOverloads constructor(val lat: Double, val lon: Double, val district: String? = null) {
    // Keep the full administrative district for cache checks, shorten only the label.
    fun cityLabel(fallback: String): String {
        val full = district ?: return fallback
        // Counties outside metropolitan cities have no parent city.
        return if (full.startsWith("강원 ") || full.startsWith("경남 ")) full.substringAfter(' ')
               else full.substringBefore(' ')
    }

    fun kmTo(other: WeatherPoint) = 111.195 * hypot(lat - other.lat,
        (lon - other.lon) * cos(Math.toRadians((lat + other.lat) / 2)))

    // KMA DFS 5 km Lambert projection (the published origin is one-based).
    fun grid(): Pair<Int, Int> {
        val p = Math.PI / 180
        val a = 30 * p
        val b = 60 * p
        fun t(x: Double) = tan(Math.PI / 4 + x / 2)
        val n = ln(cos(a) / cos(b)) / ln(t(b) / t(a))
        fun r(phi: Double) = 6371.00877 / 5 * cos(a) / n * (t(a) / t(phi)).pow(n)
        val radius = r(lat * p)
        val theta = n * (lon - 126) * p
        return (43 + radius * sin(theta)).roundToInt() to
            (136 + r(38 * p) - radius * cos(theta)).roundToInt()
    }

    fun region(): WeatherRegion? {
        // A confirmed Korean polygon also covers islands outside the legacy bounds.
        if (district != null) return regions.minByOrNull { kmTo(it.center) }
        if (lat !in 33.05..38.65 || lon !in 124.5..131.95) return null
        // Suppress observations abroad, including Tsushima and the North Korean coast.
        if (lon > 129.7 && (lat !in 37.1..37.65 || lon < 130.7)) return null
        if (lat < 34.0 && (lon !in 126.05..126.99 || lat > 33.65)) return null
        if (lon > 128.7 && lat < 34.94) return null
        if (lat > 38.36 && lon < 128.0 || lon < 125.9 && lat > 38.0) return null
        val nearest = regions.minByOrNull { kmTo(it.center) } ?: return null
        return nearest.takeIf { kmTo(it.center) <= 90 }
    }
}

internal data class WeatherRegion(val name: String, val center: WeatherPoint, val ta: String,
                                  val land: String, val uv: String, val station: Int)

// Reference towns for regional products. The local observation always uses the phone's grid.
// https://apihub.kma.go.kr/apiList.do?seqApi=10&seqApiSub=287
private fun town(name: String, lat: Double, lon: Double, ta: String, land: String, uv: String, stn: Int) =
    WeatherRegion(name, WeatherPoint(lat, lon), ta, land, uv.padEnd(10, '0'), stn)

internal val regions = listOf(
    town("서울",37.57,126.98,"11B10101","11B00000","11",108),
    town("인천",37.46,126.71,"11B20201","11B00000","28",112),
    town("수원",37.27,127.03,"11B20601","11B00000","41110",119),
    town("파주",37.76,126.78,"11B20305","11B00000","41480",99),
    town("이천",37.28,127.44,"11B20701","11B00000","41500",203),
    town("양평",37.49,127.49,"11B20503","11B00000","41830",202),
    town("동두천",37.90,127.06,"11B20401","11B00000","41250",98),
    town("백령도",37.97,124.63,"11B20201","11B00000","28720",102),
    town("춘천",37.88,127.73,"11D10301","11D10000","51110",101),
    town("원주",37.34,127.92,"11D10401","11D10000","51130",114),
    town("강릉",37.75,128.88,"11D20501","11D20000","51150",105),
    town("속초",38.20,128.58,"11D20401","11D20000","51210",90),
    town("철원",38.15,127.31,"11D10101","11D10000","51780",95),
    town("영월",37.18,128.46,"11D10501","11D10000","51750",121),
    town("태백",37.16,128.99,"11D20301","11D20000","51190",216),
    town("청주",36.64,127.49,"11C10301","11C10000","43110",131),
    town("충주",36.99,127.93,"11C10101","11C10000","43130",127),
    town("제천",37.13,128.19,"11C10201","11C10000","43150",221),
    town("대전",36.35,127.38,"11C20401","11C20000","30",133),
    town("세종",36.48,127.29,"11C20404","11C20000","36",239),
    town("서산",36.78,126.45,"11C20101","11C20000","44210",129),
    town("천안",36.81,127.15,"11C20301","11C20000","44130",232),
    town("보령",36.33,126.61,"11C20201","11C20000","44180",235),
    town("전주",35.82,127.15,"11F10201","11F10000","52110",146),
    town("군산",35.97,126.74,"21F10501","11F10000","52130",140),
    town("남원",35.42,127.39,"11F10401","11F10000","52190",247),
    town("광주",35.16,126.85,"11F20501","11F20000","29",156),
    town("목포",34.81,126.39,"21F20801","11F20000","46110",165),
    town("여수",34.76,127.66,"11F20401","11F20000","46130",168),
    town("해남",34.57,126.60,"11F20302","11F20000","46820",261),
    town("안동",36.57,128.73,"11H10501","11H10000","47170",136),
    town("대구",35.87,128.60,"11H10701","11H10000","27",143),
    town("포항",36.02,129.36,"11H10201","11H10000","47110",138),
    town("구미",36.12,128.34,"11H10602","11H10000","47190",279),
    town("문경",36.59,128.19,"11H10301","11H10000","47280",273),
    town("울진",36.99,129.40,"11H10101","11H10000","47930",130),
    town("울릉도",37.48,130.90,"11E00101","11H10000","47940",115),
    town("울산",35.54,129.31,"11H20101","11H20000","31",152),
    town("부산",35.18,129.07,"11H20201","11H20000","26",159),
    town("창원",35.23,128.68,"11H20301","11H20000","48120",155),
    town("진주",35.18,128.11,"11H20701","11H20000","48170",192),
    town("거창",35.69,127.91,"11H20502","11H20000","48880",284),
    town("제주",33.50,126.53,"11G00201","11G00000","50110",184),
    town("서귀포",33.25,126.56,"11G00401","11G00000","50130",189)
)
