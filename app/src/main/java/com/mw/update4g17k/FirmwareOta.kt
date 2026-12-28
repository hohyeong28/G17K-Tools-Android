package com.mw.update4g17k

import android.content.ContentResolver
import android.net.Uri
import android.os.SystemClock
import com.szabh.smable3.component.BleConnector
import java.io.InputStream

internal enum class OtaKind(val label: String) { UI("UI"), FIRMWARE("펌웨어") }

internal data class OtaFile(val name: String, val size: Long, val version: FirmwareVersion, val uri: Uri)
internal class OtaPackage(val firmware: OtaFile, val ui: OtaFile?) {
    fun plan(watch: FirmwareVersion) = otaSteps(watch, firmware.version, ui != null)
    fun file(kind: OtaKind) = checkNotNull(if (kind == OtaKind.UI) ui else firmware)
}

internal fun selectOtaFiles(files: List<Pair<String, Long>>, watch: FirmwareVersion): Pair<String, String?> {
    val candidates = files.filter { it.first.startsWith("otam_main_new_", true) && it.first.endsWith(".bin", true) }
    check(candidates.all { firmwareFileVersion(it.first) != null }) {
        "펌웨어 파일 이름을 확인하세요. 예) otam_main_new_9EA1_003.bin"
    }
    check(candidates.isNotEmpty()) { "FIRMWARE 폴더에 펌웨어 파일이 없습니다." }
    val version = latestFirmware(candidates)
    val firmware = candidates.single { firmwareFileVersion(it.first) == version }.first
    // Do not open or validate unrelated UI files when firmware is already current.
    val ui = if (version > watch) selectUi(files.map { it.first }) else null
    return firmware to ui
}

// A failed validation or transfer must stop the sequence before the next stream.
internal fun runOtaSteps(steps: List<OtaKind>, load: (OtaKind) -> ByteArray,
                         transmit: (Int, OtaKind, ByteArray) -> Unit) {
    check(steps == listOf(OtaKind.FIRMWARE) || steps == listOf(OtaKind.UI, OtaKind.FIRMWARE)) {
        "펌웨어 업데이트 대상이 없습니다."
    }
    val payloads = steps.associateWith(load)
    steps.forEachIndexed { index, kind -> transmit(index, kind, payloads.getValue(kind)) }
}

private val uiName = Regex("""ui_new_([0-9a-f]{4})\.bin""", RegexOption.IGNORE_CASE)

internal fun selectUi(names: List<String>): String? {
    val candidates = names.filter { it.startsWith("ui_new_", true) && it.endsWith(".bin", true) }
    check(candidates.size <= 1) { "FIRMWARE 폴더에 해당 펌웨어용 UI 파일 하나만 남겨 주세요." }
    return candidates.singleOrNull()?.also {
        check(uiName.matches(it)) { "UI 파일 이름을 확인하세요. 예) ui_new_A24C.bin" }
    }
}

// G17K UI header: 3-byte signature, 16-byte product field, x.y.z, build date, length at 56.
internal fun uiHeader(bytes: ByteArray, size: Long): FirmwareVersion {
    check(size in 81L..16L * 1024 * 1024 && bytes.size >= 80) { "UI 파일 크기 오류" }
    check(String(bytes, 0, 10, Charsets.US_ASCII) == "UI\u0000Energy\u0000") { "G17K UI 파일 헤더 오류" }
    val stored = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(56)
    check(stored.toLong() == size) { "UI 파일 길이가 헤더와 다릅니다." }
    val version = String(bytes, 19, 5, Charsets.US_ASCII)
    check(Regex("""[0-9]\.[0-9]\.[0-9]""").matches(version)) { "UI 버전 형식 오류" }
    return FirmwareVersion.parse(version)
}

internal fun readUi(input: InputStream, name: String, size: Long, version: FirmwareVersion): ByteArray {
    val match = uiName.matchEntire(name) ?: error("UI 파일 이름 오류")
    check(size in 81L..16L * 1024 * 1024) { "UI 파일 크기 오류" }
    return readChecked(input, size, match.groupValues[1], "UI").also {
        check(uiHeader(it, size) == version) { "UI 버전이 변경되었습니다." }
    }
}

internal fun otaSteps(watch: FirmwareVersion, phone: FirmwareVersion, hasUi: Boolean): List<OtaKind> = when {
    phone <= watch -> emptyList()
    hasUi -> listOf(OtaKind.UI, OtaKind.FIRMWARE)
    else -> listOf(OtaKind.FIRMWARE)
}

internal fun firmwareSummary(watch: FirmwareVersion, battery: Int, phone: FirmwareVersion? = null): String =
    buildString {
        append("워치 펌웨어 버전  $watch\n워치 배터리  $battery%")
        if (phone != null) {
            append("\n스마트폰 펌웨어 버전  $phone\n\n")
            append(firmwareResult(watch, phone))
        }
    }

internal fun readOta(input: InputStream, name: String, size: Long): ByteArray {
    val match = Regex("""otam_main_new_([0-9a-f]{4})_[0-9]{3}\.bin""", RegexOption.IGNORE_CASE)
        .matchEntire(name) ?: error("G17K OTA 파일 이름을 확인하세요.")
    check(size in 1L..10L * 1024 * 1024) { "펌웨어 파일 크기 오류" }
    return readChecked(input, size, match.groupValues[1], "펌웨어")
}

private fun readChecked(input: InputStream, size: Long, hex: String, label: String): ByteArray {
    val bytes = ByteArray(size.toInt())
    java.io.DataInputStream(input).readFully(bytes)
    check(input.read() == -1) { "$label 크기가 변경되었습니다." }
    // G17K make_uota uses CRC-16/CCITT-FALSE for the four hex digits.
    var crc = 0xffff
    for (b in bytes) {
        crc = crc xor ((b.toInt() and 255) shl 8)
        repeat(8) {
            crc = ((crc shl 1) xor (if (crc and 0x8000 != 0) 0x1021 else 0)) and 0xffff
        }
    }
    check(crc == hex.toInt(16)) { "$label CRC 불일치. 원본 OTA 파일을 확인하세요." }
    return bytes
}

internal fun checkInstalledVersion(target: FirmwareVersion, actual: FirmwareVersion) {
    check(actual == target) { "설치 버전 불일치\n목표 버전  $target\n워치 버전  $actual" }
}

internal class OtaLink {
    @Volatile var disconnected = 0L
        private set
    @Volatile private var restored = 0L

    @Synchronized fun sessionChanged(connected: Boolean) {
        if (connected) restored = disconnected else disconnected++
    }

    @Synchronized fun ready(epoch: Long) = restored > epoch && restored == disconnected
}

// Survive Activity recreation while the existing foreground BLE service owns the session.
internal object FirmwareOta {
    data class State(val message: String, val running: Boolean, val recheck: OtaCheck? = null)
    @Volatile var state: State? = null
        private set
    private val link = OtaLink()
    fun sessionChanged(connected: Boolean) = link.sessionChanged(connected)


    @Synchronized fun consume(result: State) {
        if (state === result && !result.running) state = null
    }

    @Synchronized fun start(resolver: ContentResolver, address: String, original: FirmwareVersion, pkg: OtaPackage) {
        check(state == null) { "업데이트 진행 중입니다." }
        state = State("업데이트 파일 확인 중…", true)
        kotlin.concurrent.thread(name = "g17k-ota") {
            var uiSent = false
            val target = OtaCheck(address, pkg.firmware.version, pkg.ui?.version)
            var firmwareSent = false
            state = try {
                val steps = pkg.plan(original)
                runOtaSteps(steps, { kind ->
                    val file = pkg.file(kind)
                    resolver.openInputStream(file.uri)?.use {
                        if (kind == OtaKind.UI) readUi(it, file.name, file.size, file.version)
                        else readOta(it, file.name, file.size)
                    } ?: error("${file.name} 파일을 열 수 없습니다.")
                }) { index, kind, bytes ->
                    val title = "${index + 1}/${steps.size} ${kind.label}"
                    state = State("$title 전송 준비 중…", true)
                    val epoch = UpdaterBleService.withWatch { device, io ->
                        check(address == device) { "연결된 워치가 변경됐습니다." }
                        check(FirmwareVersion.parse(io.firmwareVersion()) == original) { "워치 버전이 변경됐습니다." }
                        io.requireUpdatePower()
                        val before = link.disconnected
                        io.sendOta(kind, bytes) { state = State("$title 전송 $it%", true) }
                        before
                    }
                    if (kind == OtaKind.UI) uiSent = true
                    if (kind == OtaKind.FIRMWARE) firmwareSent = true
                    val wait = if (firmwareSent) "워치 재부팅 및 BLE 재연결 대기 중…" else "워치 적용 및 연결 확인 중…"
                    state = State("$title 전송 100%\n$wait", true)
                    awaitWatch(epoch, kind)
                }
                verify(target, manual = false)
            } catch (e: Exception) {
                val detail = e.message ?: "워치 연결과 파일을 확인하세요."
                when {
                    firmwareSent -> target.failed(detail)
                    uiSent -> State("UI 전송 완료. 업데이트 결과를 확인하지 못했습니다.\n$detail\n워치의 펌웨어와 UI 조합을 확인하세요.", false)
                    else -> State("업데이트 완료를 확인하지 못했습니다.\n$detail", false)
                }
            }
        }
    }

    private fun verify(target: OtaCheck, manual: Boolean) = target.verify(
        manual, progress = { state = State(it, true) },
        session = { link.disconnected.takeIf { BleConnector.isAvailable() &&
            BleConnector.mBluetoothGatt != null && !BleConnector.isSendStream() } }
    ) { check -> UpdaterBleService.withWatch { device, io -> check.readFrom(device, io) } }

    @Synchronized fun recheck(result: State) {
        val target = result.recheck ?: return
        if (state !== result || result.running) return
        state = State("펌웨어 버전 재확인 중…", true)
        kotlin.concurrent.thread(name = "g17k-ota-check") {
            state = try {
                verify(target, manual = true)
            } catch (e: Exception) {
                target.failed(e.message ?: "워치 연결을 확인하세요.")
            }
        }
    }

    private fun awaitWatch(epoch: Long, kind: OtaKind) {
        val start = SystemClock.elapsedRealtime()
        // UI may keep the session open. Firmware always requires a new session.
        while (SystemClock.elapsedRealtime() - start < 180_000L) {
            val stayedConnected = kind == OtaKind.UI && link.disconnected == epoch &&
                SystemClock.elapsedRealtime() - start >= 5_000L
            if ((stayedConnected || link.ready(epoch)) && BleConnector.isAvailable() &&
                BleConnector.mBluetoothGatt != null && !BleConnector.isSendStream()) return
            Thread.sleep(500)
        }
        error("재연결 대기 시간 초과. 워치 재부팅 후 버전을 다시 확인하세요.")
    }
}

internal fun uiResult(expected: FirmwareVersion, raw: String?): String {
    val actual = raw?.let { runCatching { FirmwareVersion.parse(it) }.getOrNull() }
    return when (actual) {
        null -> "워치 UI 적용 여부를 확인할 수 없습니다."
        expected -> ""
        else -> "워치 UI가 일치하지 않습니다. 설정 화면을 확인하세요."
    }
}
