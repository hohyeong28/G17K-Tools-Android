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

private fun enqueueWeather(packet: WeatherPackets, stage: (String) -> Unit): Boolean {
    stage("예보 전송 요청")
    if (!BleConnector.sendData(BleKey.WEATHER_FORECAST2, BleKeyFlag.UPDATE, packet.forecast)) return false
    stage("실시간 날씨 전송 요청")
    return BleConnector.sendData(BleKey.WEATHER_REALTIME2, BleKeyFlag.UPDATE, packet.realtime)
}

// Main-thread session state. Network, SAF and location work share a single cancellable worker.
internal class WeatherSync(private val context: Context, private val files: WatchFiles,
                           private val ready: () -> Boolean, private val busy: () -> Boolean,
                           private val locationService: () -> Boolean = { false },
                           private val client: KmaClient = KmaClient(),
                           private val connection: () -> Any? = { BleConnector.mBluetoothGatt },
                           private val enqueue: (WeatherPackets, (String) -> Unit) -> Boolean = ::enqueueWeather) {
    companion object {
        private var current: WeakReference<WeatherSync>? = null
        @Volatile var visible = false
            private set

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
    private var probe: Future<*>? = null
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

    @Volatile private var requested = false
    private var handlingWatch = false
    private var movement = WeatherMovement()
    private var queuedGrid: Pair<Int, Int>? = null
    private var passiveListening: Boolean? = null
    private var waitingForFix = false
    private var checkAfterReply = false
    private val replyDeadline = Runnable {
        waitingFor.firstOrNull()?.let { reply(it, false, timedOut = true) }
    }
    private val moveCheck = Runnable {
        queuedGrid = null
        if (!running && !requested) start()
    }

    private fun listenForMovement() {
        val token = session ?: return
        val listening = location.listen { grid, changed ->
            if (session === token && valid() && (changed || waitingForFix)) onGrid(grid)
        }
        if (listening != passiveListening) {
            passiveListening = listening
            status(if (listening) "Passive Location 감지 시작 · 30분 보조 확인"
                   else "Passive Location 사용 불가 · 30분 보조 확인 유지")
        }
    }

    private fun onGrid(grid: Pair<Int, Int>) {
        if (waitingForFix && !running) {
            waitingForFix = false
            schedule(0)
            return
        }
        if (running || requested) return // Check the latest fix again before publishing.
        if (grid == queuedGrid) return
        main.removeCallbacks(moveCheck)
        queuedGrid = null
        if (!movement.changed(grid)) return
        val wait = movement.waitMs(grid, false, SystemClock.elapsedRealtime())
        queuedGrid = grid
        val action = if (wait == 0L) "날씨 확인" else "${(wait + 59999) / 60000}분 이내 재확인"
        status("기상청 격자 이동 · ${movement.sentGrid} → $grid · $action")
        main.postDelayed(moveCheck, wait)
    }

    // Independent cadence: a same-grid probe must not postpone a regular
    // refresh, the midnight rollover or an error retry.
    private val backup = object : Runnable {
        override fun run() {
            val token = session ?: return
            main.postDelayed(this, WeatherMovement.CHECK_MS)
            if (!valid()) return
            listenForMovement()
            if (running || requested || movement.sentGrid == null) return
            status("30분 보조 위치 확인")
            probe = worker.submit {
                var reason = "위치 확인 실패"
                val point = try {
                    location.point(false, {}, { reason = it }, networkOnly = true) {
                        token === session && !requested && (visible || locationService())
                    }
                } catch (_: InterruptedException) {
                    return@submit
                } catch (_: Exception) { null }
                if (Thread.currentThread().isInterrupted) return@submit
                main.post {
                    if (session !== token || !valid() || running || requested) return@post
                    if (point == null) status("보조 위치 확인 · $reason")
                    else onGrid(location.latestGrid() ?: point.grid())
                }
            }
        }
    }

    private var refreshPending = false
    private var running = false
    private var waitingForBle = false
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
        listenForMovement()
        main.postDelayed(backup, WeatherMovement.CHECK_MS)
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
        waitingForBle = false
        requested = false
        refreshPending = false
        running = false
        failures = 0
        handlingWatch = false
        waitingForFix = false
        checkAfterReply = false
        movement = WeatherMovement()
        queuedGrid = null
        location.stopListening()
        passiveListening = null
        probe?.cancel(true)
        probe = null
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
        listenForMovement()
        if (running) refreshPending = true else if (!requested || waitingForFix) schedule(1200)
    }

    fun watchRequest() {
        if (!valid() || handlingWatch) return
        // A watch read bypasses movement throttling, even during retry backoff.
        probe?.cancel(true)
        probe = null
        main.removeCallbacks(moveCheck)
        queuedGrid = null
        requested = true
        status("워치 날씨 요청 수신")
        if (!running) schedule(0)
    }

    fun reply(key: BleKey, ok: Boolean, timedOut: Boolean = false) {
        if (!valid() || !waitingFor.remove(key)) return
        val part = if (key == BleKey.WEATHER_FORECAST2) "예보" else "실시간"
        if (ok) status("$part 워치 응답 정상 · ${2 - waitingFor.size}/2")
        if (!ok || waitingFor.isEmpty()) main.removeCallbacks(replyDeadline)
        if (!ok) {
            waitingFor.clear()
            pendingPacket = null
            lastSent = null
            val cause = if (timedOut) "응답 시간 초과" else "워치 실패 응답"
            status("날씨 재전송 대기 · $part $cause")
            if (!running && !requested && !checkAfterReply) retry()
        } else if (waitingFor.isEmpty()) {
            val report = lastSent ?: return
            val packet = pendingPacket ?: return
            pendingPacket = null
            status("날씨 전송 완료 · ${kst(report.acquired, "HH:mm")} 기준\n" + packet.logDetails(report))
        }
        if (pendingPacket == null && checkAfterReply) {
            checkAfterReply = false
            schedule(0)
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
        if (pendingPacket != null) {
            // Both SDK replies use the same two keys for every weather packet.
            checkAfterReply = true
            return
        }
        if (runCatching { busy() }.getOrDefault(true)) {
            if (!waitingForBle) status("다른 BLE 작업 진행 중 · 날씨 조회 대기")
            waitingForBle = true
            schedule(5000)
            return
        }
        waitingForBle = false
        waitingForFix = false
        running = true
        refreshPending = false
        val watch = requested
        handlingWatch = watch
        requested = false
        val baseline = movement
        main.removeCallbacks(moveCheck)
        queuedGrid = null
        task = worker.submit {
            var delay = 0L
            var missingFix = false
            var deferredUntil = 0L
            var message = "날씨 조회 재시도 대기"
            // Only fixed descriptions and counts cross to the in-app log.
            fun progress(text: String) {
                main.post { if (session === token) status(text) }
            }
            var stage = "인증키 확인"
            val report = try {
                val key = context.readWeatherKey(::progress)
                stage = "위치 확인"
                val point = location.point(watch, ::progress, { message = it }) {
                    token === session && !requested && (visible || locationService())
                }
                if (point == null) {
                    missingFix = true
                    delay = 10 * 60_000L
                    null
                } else if (baseline.waitMs(point.grid(), watch, SystemClock.elapsedRealtime()) > 0) {
                    deferredUntil = baseline.nextAutomatic
                    progress("격자 변경 · 자동 전송 20분 간격 적용")
                    null
                } else {
                    progress("국내 위치 확인 완료")
                    stage = "날씨 조회"
                    progress("$stage · 캐시 확인")
                    val data = client.load(key, point, System.currentTimeMillis(),
                        if (watch) HOUR_MS else 3 * HOUR_MS,
                        missing = { message = "날씨 미전송 · 필수 정보 누락 또는 오류($it)" },
                        log = ::progress
                    ) { token === session && !requested }
                    // A disconnect or a replaced / removed key invalidates in-flight work.
                    stage = "전송 전 인증키 재확인"
                    data?.takeIf {
                        if (token !== session) false
                        else key.sameAs(context.readWeatherKey()).also { same ->
                            if (!same) message = "날씨 미전송 · 조회 중 인증키 변경"
                            else progress("전송 전 인증키 재확인 완료")
                        }
                    }
                }
            } catch (e: WeatherFileFailure) {
                if (stage == "인증키 확인") {
                    client.clear()
                    delay = 30 * 60_000L
                }
                message = "$stage 실패 · ${e.reason}"
                null
            } catch (e: WeatherDenied) {
                client.clear()
                message = "날씨 API 인증 또는 이용 한도 확인 · ${e.reason}"
                delay = HOUR_MS
                null
            } catch (_: Exception) {
                message = "$stage 중 처리 오류 · 재시도 대기"
                null
            }
            main.post {
                if (session !== token) return@post
                handlingWatch = false
                if (!valid()) { running = false; return@post }
                when {
                    refreshPending || requested || (report != null && location.latestGrid() != report.point.grid()) -> {
                        running = false
                        requested = requested || watch
                        schedule(if (requested) 0 else 500)
                    }
                    deferredUntil > 0 -> {
                        running = false
                        schedule((deferredUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                    }
                    report == null -> {
                        status(if (!requested && delay > 0) "$message · ${delay / 60_000}분 후 재시도" else message)
                        running = false
                        waitingForFix = missingFix
                        if (missingFix && watch) requested = true
                        if (delay > 0) schedule(delay) else retry()
                    }
                    else -> publish(token, report, watch)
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
            requested = requested || force
            schedule(1000)
            return
        }
        if (force || requested || report !== lastSent) {
            if (runCatching { busy() }.getOrDefault(true)) {
                // Never hold a completed response over an OTA or a long file transfer.
                running = false
                requested = requested || force
                status("다른 BLE 작업 진행 중 · 날씨 전송 대기")
                waitingForBle = true
                schedule(5000)
                return
            }
            var stage = "날씨 패킷 생성"
            val packet = runCatching {
                WeatherPackets(report).takeIf { payload ->
                    stage = "BLE 전송 가능 상태 확인"
                    files.sendIfIdle { valid() && !busy() && enqueue(payload) { stage = it } }
                }
            }.getOrNull()
            if (packet == null) {
                status("$stage 실패 · 날씨 재전송 대기")
                requested = requested || force
                retry()
                return
            }
            movement = movement.sent(report.point.grid(), force, SystemClock.elapsedRealtime())
            lastSent = report
            pendingPacket = packet
            waitingFor.clear()
            waitingFor.add(BleKey.WEATHER_FORECAST2)
            waitingFor.add(BleKey.WEATHER_REALTIME2)
            main.postDelayed(replyDeadline, 30_000)
            status("예보 및 실시간 날씨 전송 요청 · 워치 응답 대기")
            Log.i("G17KWeather", "Weather queued, forecast days=" + report.days.count { it != null })
        } else {
            status("동일한 날씨 데이터 · 중복 전송 생략")
        }
        running = false
        requested = false
        failures = 0
        val midnightRefresh = midnight(kstDay(now) + 1) + 60_000L
        val next = minOf(midnightRefresh, report.acquired + 3 * HOUR_MS)
        schedule((next - now).coerceAtLeast(60_000))
    }
}
