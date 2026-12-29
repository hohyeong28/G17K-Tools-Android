package com.mw.update4g17k

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt

// Keep each credential on its issuing service. Never probe another host after a rejection.
internal class WeatherCredential(val value: String, val portal: Boolean) {
    fun sameAs(other: WeatherCredential?) = other?.portal == portal && other.value == value
    override fun toString() = "[weather credential]"
}

internal fun weatherKey(input: InputStream, log: (String) -> Unit = {}): WeatherCredential {
    val bytes = input.limited(2048) { throw WeatherFileFailure("weather.txt 크기 초과 · 최대 2048 B") }
    log("weather.txt 읽기 성공 · ${bytes.size} B")
    val raw = try {
        Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            .removePrefix("\uFEFF").trim()
    } catch (_: java.nio.charset.CharacterCodingException) {
        throw WeatherFileFailure("weather.txt 인코딩 오류 · UTF-8 필요")
    }
    if (raw.isEmpty()) throw WeatherFileFailure("weather.txt 내용 없음")
    val prefix = Regex("(?i)^(authKey|serviceKey)[ \\t]*=[ \\t]*").find(raw)
    val value = raw.drop(prefix?.value?.length ?: 0)
        .replace("%2B", "+", true).replace("%2F", "/", true).replace("%3D", "=", true)
    if (!value.matches(Regex("[A-Za-z0-9._~+/-]{8,512}={0,2}"))) {
        val reason = when {
            value.isEmpty() -> "인증키 없음"
            '\n' in value || '\r' in value -> "여러 줄 입력"
            value.any { it.isWhitespace() } -> "공백 포함"
            !value.matches(Regex("[A-Za-z0-9._~+/-]+={0,2}")) -> "허용되지 않는 문자 또는 잘못된 패딩"
            else -> "길이 오류 · 패딩 제외 8~512자 필요"
        }
        throw WeatherFileFailure("인증키 형식 오류 · $reason")
    }
    log("인증키 형식 정상 · ${value.length}자")
    val portal = when (prefix?.groupValues?.get(1)?.lowercase()) {
        "authkey" -> false
        "servicekey" -> true
        else -> value.matches(Regex("[a-fA-F0-9]{64}|[A-Za-z0-9+/]{86}=="))
    }
    return WeatherCredential(value, portal)
}

private fun InputStream.limited(maxBytes: Int, overflow: () -> Nothing = { throw IOException("Weather response too large") }): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(minOf(8192, maxBytes + 1))
    while (true) {
        val n = read(buffer)
        if (n < 0) return out.toByteArray()
        if (out.size() + n > maxBytes) overflow()
        out.write(buffer, 0, n)
    }
}

// All parameters other than the secret are integers or internal KMA region codes.
// No logging of URLs, response bodies, Android paths, coordinates or exceptions.
internal fun kmaDownload(path: String, key: WeatherCredential): String {
    val endpoint = if (key.portal) {
        require(path.startsWith("typ02/openApi/"))
        "https://apis.data.go.kr/1360000/" + path.removePrefix("typ02/openApi/") + "&serviceKey="
    } else {
        "https://apihub.kma.go.kr/api/$path&authKey="
    }
    val url = URL(endpoint + URLEncoder.encode(key.value, "UTF-8"))
    val conn = url.openConnection() as HttpsURLConnection
    return try {
        conn.instanceFollowRedirects = false
        conn.useCaches = false
        conn.connectTimeout = 4500
        conn.readTimeout = 7000
        when (val code = conn.responseCode) {
            200 -> conn.inputStream.use { it.limited(1_500_000).toString(Charsets.UTF_8) }.trimStart('\uFEFF')
            401, 403, 429 -> throw WeatherDenied("HTTP $code")
            else -> throw WeatherHttpFailure(code)
        }
    } finally {
        conn.disconnect()
    }
}

private class WeatherHttpFailure(val code: Int) : IOException()
internal class WeatherDenied(val reason: String = "접근 거부") : IOException("Weather service denied request")

internal fun kmaRows(text: String, problem: (String) -> Unit = {}, onTotal: (Int) -> Unit = {}): List<JsonObject> {
    val json = JsonParser.parseString(text).asJsonObject
    val response = json.getAsJsonObject("response") ?: return emptyList()
    val status = response.getAsJsonObject("header")?.field("resultCode") ?: return emptyList()
    if (status in listOf("20", "22", "30", "31", "32")) throw WeatherDenied("기상청 응답 코드 $status")
    if (status != "00" && status != "0") {
        problem(if (status.matches(Regex("[0-9]{1,3}"))) "기상청 응답 코드 $status" else "기상청 응답 오류")
        return emptyList()
    }
    val body = response.getAsJsonObject("body") ?: return emptyList()
    body.field("totalCount")?.toIntOrNull()?.let(onTotal)
    val items = body.get("items")?.takeIf { it.isJsonObject } ?: return emptyList()
    val item = items.asJsonObject.get("item") ?: return emptyList()
    if (item.isJsonObject) return listOf(item.asJsonObject)
    return if (item.isJsonArray) item.asJsonArray.filter { it.isJsonObject }.map { it.asJsonObject } else emptyList()
}

// KMA's fixed-column ASOS service uses 10 metres per VS unit. Reject missing observations.
internal fun visibilityKm(text: String, stamp: String, nearest: List<Int>): Int? {
    val readings = mutableMapOf<Int, Int>()
    val separator = Regex("[,\\s]+")
    var vsColumn = 32 // Current KMA ASOS schema includes RN_JUN.
    for (line in text.lineSequence()) {
        if (line.startsWith('#')) {
            val columns = line.substring(1).trim().split(separator)
            if (columns.getOrNull(1) == "STN" && "VS" in columns) vsColumn = columns.indexOf("VS")
            continue
        }
        val row = line.trim().split(separator)
        if (row.size <= vsColumn || row.first() != stamp) continue
        val station = row[1].toIntOrNull() ?: continue
        val vs = row[vsColumn].toDoubleOrNull()?.takeIf { it in 0.0..10000.0 } ?: continue
        readings[station] = (vs / 100).roundToInt()
    }
    return nearest.firstNotNullOfOrNull { readings[it] }
}

private const val LOCAL = "typ02/openApi/VilageFcstInfoService_2.0"
private const val MID = "typ02/openApi/MidFcstInfoService"
private const val UV = "typ02/openApi/LivingWthrIdxServiceV3/getUVIdxV3"

internal class KmaClient(private val download: (String, WeatherCredential) -> String = ::kmaDownload) {
    // Single worker only. Cache issue-specific responses in RAM; never persist credentials.
    private var credential: ByteArray? = null
    private var recent: WeatherReport? = null
    private var productGrid: Pair<Int, Int>? = null
    private val products = LinkedHashMap<String, List<JsonObject>>()

    fun clear() {
        credential = null
        recent = null
        productGrid = null
        products.clear()
    }

    fun load(key: WeatherCredential, point: WeatherPoint, now: Long, maxAge: Long,
             missing: (String) -> Unit = {}, log: (String) -> Unit = {}, active: () -> Boolean): WeatherReport? {
        val fingerprint = MessageDigest.getInstance("SHA-256").run {
            update(if (key.portal) 1.toByte() else 0.toByte())
            digest(key.value.toByteArray())
        }
        if (!fingerprint.contentEquals(credential)) {
            clear()
            credential = fingerprint
        }
        val area = point.region() ?: return null
        val grid = point.grid()
        val name = point.cityLabel(area.name)
        log("현재 지역 $name · 기상청 격자 $grid")
        recent?.let { old ->
            val before = old.point.grid()
            if (before != grid) {
                log("격자 변경 · ${old.city} $before → $name $grid · 날씨 재조회")
            } else if (old.city != name) {
                log("같은 격자 내 지역 변경 · ${old.city} → $name")
            }
        }
        if (grid != productGrid) {
            products.clear()
            productGrid = grid
        }
        recent?.takeIf { it.usable(now, point, maxAge) }?.let { log("기존 날씨 데이터 재사용"); return it }
        log("기상청 날씨 조회 시작")
        val errors = linkedSetOf<String>()
        val (x, y) = grid
        val today = kstDay(now)
        fun incomplete(field: String) {
            val details = if (errors.isEmpty()) "" else " · 조회 중 " + errors.joinToString(", ")
            missing(field + details)
        }
        val data = KmaForecast(now, ::incomplete)
        fun get(path: String): String {
            if (!active() || Thread.currentThread().isInterrupted) throw CancellationException()
            return try {
                download(path, key)
            } catch (e: WeatherDenied) {
                throw e
            } catch (e: IOException) {
                errors += when (e) {
                    is WeatherHttpFailure -> "HTTP ${e.code}"
                    is java.net.SocketTimeoutException -> "통신 시간 초과"
                    is java.net.UnknownHostException -> "서버 주소 확인 실패"
                    is javax.net.ssl.SSLException -> "보안 연결 실패"
                    is java.net.ConnectException -> "서버 연결 실패"
                    else -> "네트워크 또는 응답 읽기 오류"
                }
                ""
            }
        }
        fun rows(path: String): List<JsonObject> {
            products[path]?.let { return it }
            // Five days of hourly fields may span more than one 1,000-row page.
            var total = 0
            val parsed = mutableListOf<JsonObject>()
            for (page in 1..3) {
                val raw = get("$path&dataType=JSON&pageNo=$page&numOfRows=1000")
                val batch = try {
                    kmaRows(raw, { errors += it }) { total = it }
                } catch (_: RuntimeException) {
                    if (raw.isNotBlank()) errors += "응답 형식 오류"
                    emptyList()
                }
                if (batch.isEmpty()) break
                parsed.addAll(batch)
                if (parsed.size >= total || "/getVilageFcst?" !in path) break
            }
            if (parsed.isNotEmpty() && parsed.size >= total) {
                if (products.size >= 16) products.remove(products.keys.first())
                products[path] = parsed
            }
            return parsed
        }

        fun grid(method: String, base: Long): List<JsonObject> {
            val date = kst(base, "yyyyMMdd")
            val time = kst(base, "HHmm")
            return rows("$LOCAL/$method?base_date=$date&base_time=$time&nx=$x&ny=$y")
        }

        // Medium-range / UV / ASOS subscriptions can differ from the local forecast grant.
        val denied = mutableSetOf<String>()
        fun extra(path: String): List<JsonObject> {
            val service = path.substringBefore('?')
            if (service in denied) return emptyList()
            return try { rows(path) } catch (_: WeatherDenied) {
                denied.add(service)
                emptyList()
            }
        }

        val hour = issue(now, 0, 1, 15)
        val ncst = grid("getUltraSrtNcst", hour).ifEmpty { grid("getUltraSrtNcst", hour - HOUR_MS) }
        if (ncst.isEmpty()) {
            incomplete("초단기실황")
            return null
        }
        data.observation(ncst)
        val base = issue(now, 2, 3, 15)
        data.forecast(grid("getVilageFcst", base).ifEmpty { grid("getVilageFcst", base - 3 * HOUR_MS) })
        if (data.needsEarlierIssue()) {
            // Later runs omit today's morning low and, after 15:00, the afternoon high.
            val early = midnight(today) + 2 * HOUR_MS
            if (base > early) data.forecast(grid("getVilageFcst", early), onlyToday = true)
        }
        val nearBase = issue(now, 0, 1, 45) + 30 * 60000L
        try {
            data.forecast(grid("getUltraSrtFcst", nearBase).ifEmpty {
                grid("getUltraSrtFcst", nearBase - HOUR_MS)
            })
        } catch (_: WeatherDenied) {
            // SKY from the village forecast still describes the current hour.
        }

        val days = MutableList(7) { data.daily(it) }
        if (days.first() == null) return null
        val mediumDays = mutableSetOf<Int>()
        val mediumGaps = mutableMapOf<Int, String>()
        if (days.any { it == null }) {
            var noResponse = "중기 기온 미수신 · 중기 날씨 미조회"
            val mid = issue(now, 18, 24, 15)
            for (time in listOf(mid, mid - DAY_MS)) {
                val stamp = kst(time, "yyyyMMddHHmm")
                val ta = extra("$MID/getMidTa?regId=${area.ta}&tmFc=$stamp").firstOrNull() ?: continue
                noResponse = "중기 날씨 미수신"
                val land = extra("$MID/getMidLandFcst?regId=${area.land}&tmFc=$stamp").firstOrNull() ?: continue
                for (i in 1..6) if (days[i] == null) {
                    val offset = (today + i - kstDay(time)).toInt()
                    days[i] = midForecast(ta, land, offset) { reason ->
                        // Retain the most recent issue's diagnosis unless the older issue fills the gap.
                        mediumGaps.getOrPut(i) { reason }
                    }
                    if (days[i] != null) {
                        mediumDays.add(i)
                        mediumGaps.remove(i)
                    }
                }
                if (days.none { it == null }) break
            }
            for (i in days.indices) if (days[i] == null) mediumGaps.getOrPut(i) { noResponse }
        }

        val uvTime = issue(now, 0, 3, 15)
        val stamp = kst(uvTime, "yyyyMMddHH")
        val province = area.uv.take(2).padEnd(10, '0')
        val uvApi = if (key.portal) "typ02/openApi/LivingWthrIdxServiceV5/getUVIdxV5" else UV
        val uvRows = extra("$uvApi?areaNo=${area.uv}&time=$stamp").ifEmpty {
            if (province == area.uv) emptyList() else extra("$uvApi?areaNo=$province&time=$stamp")
        }
        val uv = uvRows.firstOrNull()
        if (uv != null) for (i in days.indices) {
            days[i] = days[i]?.copy(uv = uvByDay(uv, uvTime, today + i))
        }
        val closest = regions.sortedBy { point.kmTo(it.center) }.take(4).map { it.station }
        fun visibility(time: Long): Int? {
            val tm = kst(time, "yyyyMMddHHmm")
            if (key.portal) {
                val date = tm.take(8)
                val hh = tm.substring(8, 10)
                val entries = extra("typ02/openApi/AsosHourlyInfoService/getWthrDataList?dataCd=ASOS" +
                    "&dateCd=HR&startDt=$date&startHh=$hh&endDt=$date&endHh=$hh&stnIds=${closest.first()}")
                return entries.firstOrNull { it.field("tm") == kst(time, "yyyy-MM-dd HH:mm") }
                    ?.number("vs", 0..10000)?.let { (it / 100.0).roundToInt() }
            }
            if ("asos" in denied) return null
            val text = try {
                get("typ01/url/kma_sfctm2.php?tm=$tm&stn=0&help=0&disp=0")
            } catch (_: WeatherDenied) {
                denied.add("asos")
                return null
            }
            return visibilityKm(text, tm, closest)
        }
        val previous = recent?.takeIf { it.usable(now, point, 3 * HOUR_MS) }
        val reusedDays = mutableSetOf<Int>()
        val reusedFields = mutableListOf<String>()
        if (previous != null) for (i in days.indices) {
            if (days[i] == null && previous.days[i] != null) {
                days[i] = previous.days[i]
                reusedDays.add(i)
            }
        }
        val visibility = visibility(hour) ?: visibility(hour - HOUR_MS)
            ?: previous?.current?.visibility?.also { reusedFields.add("가시거리") }
        val todayUv = days[0]?.uv ?: previous?.current?.uv?.also { reusedFields.add("자외선지수") }
        val current = data.current(days[0], visibility, todayUv) ?: return null
        days[0] = current
        if (!active()) return null
        return WeatherReport(point, name, now, current, days,
            mediumDays, reusedDays, reusedFields, mediumGaps)
            .also { recent = it; log("날씨 데이터 수신 완료 · 예보 ${it.days.count { day -> day != null }}일") }
    }
}
