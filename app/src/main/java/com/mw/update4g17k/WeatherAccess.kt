package com.mw.update4g17k

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import android.os.CancellationSignal
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

// Worker thread only. A missing or revoked grant suspends weather without launching a picker.
internal class WeatherFileFailure(val reason: String) : Exception(reason)

internal fun Context.readWeatherKey(log: (String) -> Unit = {}): WeatherCredential {
    var stage = "BnTDB 접근 권한 확인"
    try {
        val resolver = contentResolver
        val tree = savedBntRoot() ?: throw WeatherFileFailure("BnTDB 상위 폴더 읽기 권한 없음")
        log("BnTDB 상위 폴더 읽기 권한 확인")
        stage = "BnTDB 하위 폴더 조회"
        log("$stage 시작")
        val folder = resolver.bntDirectory(tree, "WEATHER")
        log("WEATHER 폴더 확인")
        stage = "WEATHER 파일 목록 조회"
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder)
        val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE)
        val id = resolver.query(children, columns, null, null, null)?.use { cursor ->
            var found: String? = null
            while (cursor.moveToNext()) {
                if (cursor.getString(2) == Document.MIME_TYPE_DIR ||
                    !cursor.getString(0).equals("weather.txt", true)) continue
                if (found != null) throw WeatherFileFailure("weather.txt 파일 중복")
                found = cursor.getString(1)
            }
            found ?: throw WeatherFileFailure("WEATHER에 weather.txt 파일 없음")
        } ?: throw WeatherFileFailure("WEATHER 파일 목록 조회 실패")
        log("weather.txt 파일 확인")
        stage = "weather.txt 열기"
        val input = resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id))
            ?: throw WeatherFileFailure("weather.txt 열기 실패")
        stage = "weather.txt 읽기"
        return input.use { weatherKey(it, log) }
    } catch (e: FolderLookupFailure) {
        throw WeatherFileFailure(if (e.duplicate) "WEATHER 폴더 중복" else "WEATHER 폴더 없음")
    } catch (e: WeatherFileFailure) {
        throw e
    } catch (e: Exception) {
        // Provider exception messages may include private paths.
        val reason = when (e) {
            is SecurityException -> "접근 거부"
            is java.io.FileNotFoundException -> "파일 또는 폴더를 찾을 수 없음"
            is java.io.IOException -> "입출력 오류"
            else -> "저장소 처리 오류"
        }
        throw WeatherFileFailure("$stage 실패 · $reason")
    }
}

internal class WeatherLocation(private val context: Context) {
    // No background location permission, no repeating updates, no stored location history.
    private var last: Location? = null
    private var lastAttempt = -1L

    private fun allowed() = listOf(Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.ACCESS_FINE_LOCATION).any {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun age(fix: Location): Long =
        (SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos) / 1_000_000

    private fun consider(fix: Location?) {
        if (fix == null || age(fix) !in 0L..12 * HOUR_MS ||
            (fix.hasAccuracy() && fix.accuracy > 10_000) ||
            (fix.latitude == 0.0 && fix.longitude == 0.0)) return
        if (last == null || fix.elapsedRealtimeNanos > last!!.elapsedRealtimeNanos) last = fix
    }

    @SuppressLint("MissingPermission")
    fun point(failure: (String) -> Unit, visible: () -> Boolean): WeatherPoint? {
        if (!allowed()) {
            last = null
            failure("위치 권한 없음")
            return null
        }
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return null.also { failure("위치 서비스 사용 불가") }
        if (!LocationManagerCompat.isLocationEnabled(manager)) return null.also { failure("스마트폰 위치 기능 꺼짐") }
        val network = LocationManager.NETWORK_PROVIDER
        val gps = LocationManager.GPS_PROVIDER
        for (provider in listOf(network, gps, LocationManager.PASSIVE_PROVIDER)) {
            consider(runCatching { manager.getLastKnownLocation(provider) }.getOrNull())
        }
        val now = SystemClock.elapsedRealtime()
        if (visible() && (last == null || age(last!!) > 10 * 60_000L) &&
            (lastAttempt < 0 || now - lastAttempt > 120_000)) {
            lastAttempt = now
            val fine = ContextCompat.checkSelfPermission(context,
                Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            for (provider in listOf(network, gps)) {
                if (!visible() || (provider == gps && !fine)) break
                if (!runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false)) continue
                val signal = CancellationSignal()
                val result = CountDownLatch(1)
                var location: Location? = null
                try {
                    LocationManagerCompat.getCurrentLocation(manager, provider, signal, Executor { it.run() }) {
                        location = it
                        result.countDown()
                    }
                    if (result.await(if (provider == gps) 7L else 4L, TimeUnit.SECONDS)) consider(location)
                } catch (_: RuntimeException) {
                    // A provider can be disabled while waiting for the one-shot fix.
                } finally {
                    signal.cancel()
                }
                if (last?.let { age(it) in 0L..10 * 60_000L } == true) break
            }
        }
        val fix = last?.takeIf { age(it) in 0L..12 * HOUR_MS }
            ?: return null.also { failure("유효한 위치 미확보 · 12시간 이내 위치 필요") }
        return WeatherPoint(fix.latitude, fix.longitude).takeIf { it.region() != null }
            ?: return null.also { failure("국내 날씨 지원 지역 밖") }
    }
}
