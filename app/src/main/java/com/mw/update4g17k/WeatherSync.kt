package com.mw.update4g17k

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.szabh.smable3.BleKey
import com.szabh.smable3.BleKeyFlag
import com.szabh.smable3.component.BleConnector
import com.szabh.smable3.entity.BleWeather2
import com.szabh.smable3.entity.BleWeatherForecast2
import com.szabh.smable3.entity.BleWeatherRealtime2
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.Future

private fun WeatherDay?.asBle() = BleWeather2().also { out ->
    val day = this ?: return@also // Empty forecast slot, never synthesize a missing date.
    out.mCurrentTemperature = day.temperature
    out.mMinTemperature = day.low
    out.mMaxTemperature = day.high
    out.mWeatherCode = day.code
    day.humidity?.let { out.mHumidity = it }
    day.wind?.let { out.mWindSpeed = it }
    day.rain?.let { out.mPrecipitation = it }
    day.visibility?.let { out.mVisibility = it }
    day.uv?.let { out.mUltraVioletIntensity = it }
}

// Weather V2 byte 19 is reserved by the bundled SDK. G17K 0.1.2+ reads it
// after a whole forecast day has been copied to realtime at midnight.
// The existing numeric fields and the 92/212 byte packet lengths stay unchanged.
internal object WeatherWire {
    const val HEADER_SIZE = 72
    const val DAY_SIZE = 20
    const val NO_RAIN = 1
    const val NO_UV = 2
    const val NO_VISIBILITY = 4
    const val NO_HUMIDITY = 8
    const val NO_WIND = 16
    private const val TODAY = 0xa0
    private const val FUTURE = 0xc0

    fun mark(packet: ByteArray, index: Int, day: WeatherDay?) {
        val pos = HEADER_SIZE + (index + 1) * DAY_SIZE - 1
        check(packet[pos] == 0.toByte()) // never overwrite an SDK data field
        var flags = if (index == 0) TODAY else FUTURE
        if (day?.rain == null) flags = flags or NO_RAIN
        if (day?.uv == null) flags = flags or NO_UV
        if (day?.visibility == null) flags = flags or NO_VISIBILITY
        if (day?.humidity == null) flags = flags or NO_HUMIDITY
        if (day?.wind == null) flags = flags or NO_WIND
        packet[pos] = flags.toByte()
    }
}

internal class WeatherPackets(report: WeatherReport) {
    private val seconds = (report.acquired / 1000L).toInt() // SDK converts Unix seconds to local BleTime.
    val forecast = BleWeatherForecast2().apply {
        mTime = seconds
        mCityName = report.city
        mWeather1 = report.days[0].asBle()
        mWeather2 = report.days[1].asBle()
        mWeather3 = report.days[2].asBle()
        mWeather4 = report.days[3].asBle()
        mWeather5 = report.days[4].asBle()
        mWeather6 = report.days[5].asBle()
        mWeather7 = report.days[6].asBle()
    }.toByteArray().also { packet ->
        check(packet.size == 212)
        for (index in 0..6) WeatherWire.mark(packet, index, report.days[index])
    }
    val realtime = BleWeatherRealtime2().apply {
        mTime = seconds
        mCityName = report.city
        mWeather = report.current.asBle()
    }.toByteArray().also { packet ->
        check(packet.size == 92)
        WeatherWire.mark(packet, 0, report.current)
    }
}

private fun enqueueWeather(packet: WeatherPackets) =
    BleConnector.sendData(BleKey.WEATHER_FORECAST2, BleKeyFlag.UPDATE, packet.forecast) &&
        BleConnector.sendData(BleKey.WEATHER_REALTIME2, BleKeyFlag.UPDATE, packet.realtime)

// Main-thread session state. Network, SAF and location work share a single cancellable worker.
internal class WeatherSync(private val context: Context, private val files: WatchFiles,
                           private val ready: () -> Boolean, private val busy: () -> Boolean,
                           private val client: KmaClient = KmaClient(),
                           private val connection: () -> Any? = { BleConnector.mBluetoothGatt },
                           private val enqueue: (WeatherPackets) -> Boolean = ::enqueueWeather) {
    companion object {
        private var current: WeakReference<WeatherSync>? = null
        @Volatile private var visible = false

        // Main thread only. Buffer unseen messages without retaining the activity.
        private const val MAX_PENDING_LOGS = 20
        private val pendingLogs = java.util.ArrayDeque<Pair<String, Long>>()
        private var logSink: WeakReference<(String, Long) -> Unit>? = null

        fun foreground(sink: ((String, Long) -> Unit)?) {
            visible = sink != null
            logSink = sink?.let { WeakReference(it) }
            if (sink != null) {
                while (pendingLogs.isNotEmpty()) {
                    val (message, at) = pendingLogs.removeFirst()
                    sink(message, at)
                }
                current?.get()?.refresh()
            }
        }

        fun accessChanged() { current?.get()?.refresh() }
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "g17k-weather") }
    private val location = WeatherLocation(context)
    @Volatile private var session: Any? = null
    private var gatt: Any? = null
    private var task: Future<*>? = null
    private var lastSent: WeatherReport? = null
    private var pendingPacket: WeatherPackets? = null
    private val waitingFor = mutableSetOf<BleKey>()

    private fun status(text: String) {
        if (current?.get() !== this) return
        val at = System.currentTimeMillis()
        val sink = logSink?.get()
        if (sink != null) {
            sink(text, at)
        } else {
            if (pendingLogs.size >= MAX_PENDING_LOGS) pendingLogs.removeFirst()
            pendingLogs.add(text to at)
        }
    }

    private var requested = false
    private var refreshPending = false
    private var running = false
    private var lastRequest = -60_000L
    private var failures = 0
    private val check = Runnable { start() }

    private fun valid() = session != null && gatt != null && gatt === connection() &&
        runCatching { ready() }.getOrDefault(false)

    fun connect() {
        disconnect()
        if (worker.isShutdown || !runCatching { ready() }.getOrDefault(false)) return
        session = Any()
        gatt = connection()
        current = WeakReference(this)
        status("날씨 확인 중")
        schedule(2000)
    }

    fun disconnect() {
        if (pendingPacket != null) status("날씨 전송 미확인 · 연결 종료(워치 응답 ${2 - waitingFor.size}/2)")
        pendingPacket = null
        waitingFor.clear()
        if (current?.get() === this) current = null
        session = null
        gatt = null
        lastSent = null
        requested = false
        refreshPending = false
        running = false
        failures = 0
        lastRequest = -60_000
        main.removeCallbacksAndMessages(null)
        task?.cancel(true)
        task = null
    }

    fun close() {
        disconnect()
        worker.shutdownNow()
    }

    private fun schedule(delay: Long) {
        main.removeCallbacks(check)
        if (valid()) main.postDelayed(check, delay)
    }

    private fun refresh() {
        if (running) refreshPending = true else schedule(1200)
    }

    fun watchRequest() {
        if (!valid() || SystemClock.elapsedRealtime() - lastRequest < 30_000) return
        lastRequest = SystemClock.elapsedRealtime()
        requested = true
        if (!running) schedule(0)
    }

    fun reply(key: BleKey, ok: Boolean) {
        if (!valid() || !waitingFor.remove(key)) return
        if (!ok) {
            waitingFor.clear()
            pendingPacket = null
            lastSent = null
            val part = if (key == BleKey.WEATHER_FORECAST2) "예보" else "실시간"
            status("날씨 재전송 대기 · $part 응답 실패 또는 시간 초과")
            if (!running) retry()
        } else if (waitingFor.isEmpty()) {
            val report = lastSent ?: return
            val packet = pendingPacket ?: return
            pendingPacket = null
            status("날씨 전송 완료 · ${kst(report.acquired, "HH:mm")} 기준\n" + packet.logDetails(report))
        }
    }

    private fun retry() {
        running = false
        failures = (failures + 1).coerceAtMost(4)
        schedule(when (failures) {
            1 -> 2 * 60_000L
            2 -> 10 * 60_000L
            3 -> 30 * 60_000L
            else -> HOUR_MS
        })
    }

    private fun start() {
        val token = session ?: return
        if (!valid() || running) return
        if (runCatching { busy() }.getOrDefault(true)) { schedule(5000); return }
        running = true
        refreshPending = false
        val watch = requested
        requested = false
        task = worker.submit {
            var delay = 0L
            var message = "날씨 조회 재시도 대기"
            val report = try {
                val key = runCatching { context.readWeatherKey() }.getOrNull()
                if (key == null) {
                    client.clear()
                    message = "BnTDB 폴더 권한 또는 weather.txt 확인"
                    delay = 30 * 60_000L
                    null
                } else {
                    val point = location.point { visible && token === session }
                    if (point == null) {
                        message = "국내 위치 정보 대기"
                        delay = 10 * 60_000L
                        null
                    } else {
                        val data = client.load(key, point, System.currentTimeMillis(),
                            if (watch) HOUR_MS else 3 * HOUR_MS,
                            missing = { message = "날씨 미전송 · 필수 정보 누락 또는 오류($it) · 재시도 대기" }
                        ) { token === session }
                        // A disconnect or a replaced / removed key invalidates in-flight work.
                        data?.takeIf { token === session && key.sameAs(context.readWeatherKey()) }
                    }
                }
            } catch (_: WeatherDenied) {
                client.clear()
                message = "날씨 API 인증 또는 이용 한도 확인"
                delay = HOUR_MS
                null
            } catch (_: Exception) { null }
            main.post {
                if (session !== token) return@post
                if (!valid()) { running = false; return@post }
                when {
                    refreshPending -> {
                        running = false
                        requested = requested || watch
                        schedule(500)
                    }
                    report == null -> {
                        status(message)
                        running = false
                        if (requested) schedule(500) else if (delay > 0) schedule(delay) else retry()
                    }
                    requested && System.currentTimeMillis() - report.acquired >= HOUR_MS -> {
                        running = false
                        schedule(0)
                    }
                    else -> publish(token, report, watch || requested)
                }
            }
        }
    }

    private fun publish(token: Any, report: WeatherReport, force: Boolean) {
        if (token !== session) return
        if (!valid()) { running = false; return }
        val now = System.currentTimeMillis()
        if (!report.usable(now, report.point, if (force || requested) HOUR_MS else 3 * HOUR_MS)) {
            running = false
            schedule(1000)
            return
        }
        if (force || requested || report !== lastSent) {
            if (runCatching { busy() }.getOrDefault(true)) {
                // Never hold a completed response over an OTA or a long file transfer.
                running = false
                requested = requested || force
                schedule(5000)
                return
            }
            val packet = runCatching {
                WeatherPackets(report).takeIf { payload ->
                    files.sendIfIdle { valid() && !busy() && enqueue(payload) }
                }
            }.getOrNull()
            if (packet == null) {
                status("날씨 전송 대기")
                requested = requested || force
                retry()
                return
            }
            lastSent = report
            pendingPacket = packet
            waitingFor.clear()
            waitingFor.add(BleKey.WEATHER_FORECAST2)
            waitingFor.add(BleKey.WEATHER_REALTIME2)
            status("날씨 전송 요청")
            Log.i("G17KWeather", "Weather queued, forecast days=" + report.days.count { it != null })
        }
        running = false
        requested = false
        failures = 0
        val midnightRefresh = midnight(kstDay(now) + 1) + 60_000L
        val next = minOf(midnightRefresh, report.acquired + 3 * HOUR_MS)
        schedule((next - now).coerceAtLeast(60_000))
    }
}
