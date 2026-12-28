package com.mw.update4g17k

import java.security.SecureRandom

private const val UPDATE = "/golf/update"
private const val INCOMING = "$UPDATE/incoming"

internal data class RequestId(val id: Int, val base: Int, val target: Int)
internal data class PendingUpdate(val key: RequestId, val release: ByteArray, val started: Long) {
    fun packet(): ByteArray {
        val out = ByteArray(28)
        val b = out.little()
        b.put("GUP1".toByteArray(Charsets.US_ASCII))
        b.putInt(key.id).putInt(key.base).putInt(key.target)
        b.putInt(release.size).putInt(release.crc().toInt()).putInt(out.crc(end = 24).toInt())
        return out
    }
}

internal data class ApplyStatus(val key: RequestId, val state: Int, val detail: Int) {
    companion object {
        fun parse(data: ByteArray): ApplyStatus {
            check(data.size == 28 && String(data, 0, 4, Charsets.US_ASCII) == "GUS1" &&
                data.little().getInt(24) == data.crc(end = 24).toInt()) { "워치 상태 파일 오류" }
            val b = data.little()
            b.position(4)
            return ApplyStatus(RequestId(b.int, b.int, b.int), b.int, b.int).also {
                check(it.state in 1..7) { "알 수 없는 워치 상태" }
            }
        }
    }

    fun failure(): Nothing {
        val reason = when (state) {
            4 -> "골프를 종료한 후 다시 시도하세요."
            5 -> "워치에서 업데이트를 거부했습니다. SERVER와 워치 DB를 확인하세요."
            6 -> "워치에서 기존 DB로 복원했습니다."
            7 -> "워치 DB 복구가 필요합니다. 저장소를 점검하세요."
            else -> "워치 처리 오류"
        }
        error("$reason (상태 $state, 상세 $detail)")
    }
}

internal class DbTransfer(
    private val io: DbIo,
    private val progress: (String) -> Unit,
    private val save: (PendingUpdate?) -> Unit,
    private val pause: (Long) -> Unit = { Thread.sleep(it) }
) {
    private fun active() = checkNotNull(io.read(WatchFiles.PATH, 512)).also {
        parseRelease(it).checkWatchPaths()
    }

    fun installedRelease() = parseRelease(active()).number

    private fun status(): ApplyStatus? {
        val data = io.read("$UPDATE/status.dat", 28, optional = true) ?: return null
        return ApplyStatus.parse(data)
    }

    private fun ensureIdle() {
        val current = status() ?: return
        if (current.state == 7) current.failure()
        check(current.state !in 1..2) { "워치에서 DB를 처리 중입니다. 완료 후 다시 확인하세요." }
    }

    fun compare(reader: BntReader, show: (String) -> Unit): Delta? {
        val base = active()
        val old = parseRelease(base)
        val phone = reader.releaseNumber()
        val comparison = releaseComparisonMessage(old.number.toLong(), phone)
        show(comparison)
        if (old.number >= phone) return null
        ensureIdle()
        progress("스마트폰에서 워치 릴리즈의 카탈로그 확인 중…")
        check(old.catalog.size in 96..(16L * 1024 * 1024)) { "워치 카탈로그 크기 오류" }
        // Only reuse the exact catalog fingerprinted by the connected watch.
        val local = try {
            val path = "releases/${old.number.six()}/${old.catalog.path}"
            reader.readPayload(old.catalog.copy(path = path)).also { old.catalog.verify(it) }
        } catch (_: java.io.IOException) {
            null
        } catch (_: IllegalStateException) {
            null
        } catch (_: NoSuchElementException) {
            null
        }
        val catalog = local ?: run {
            progress("워치 카탈로그 수신 중  0%")
            var last = 0
            checkNotNull(io.read("/golf/${old.catalog.path}", old.catalog.size.toInt()) { done, total ->
                val percent = (done * 100L / total).toInt()
                if (percent != last) {
                    progress("워치 카탈로그 수신 중  $percent% ($done / $total B)")
                    last = percent
                }
            }).also { old.catalog.verify(it) }
        }
        progress("스마트폰 누적 DB와 비교 중…")
        val server = reader.metadata()
        check(server.db.release.toLong() == phone) { "검사 중 SERVER 변경됨" }
        return planDelta(base, catalog, server, reader)
    }

    fun transmit(delta: Delta, reader: BntReader) {
        val server = reader.metadata()
        check(server.db.release == delta.db.release &&
            server.latest.get("manifest_sha256").asString == delta.manifestSha) {
            "SERVER가 변경됐습니다. 다시 비교하세요."
        }
        ensureIdle()
        check(active().contentEquals(delta.base)) { "워치 DB가 변경됐습니다. 다시 비교하세요." }
        var sent = 0L
        var lastPercent = -1
        delta.files.forEachIndexed { i, f ->
            // Reuse the control files parsed for comparison. Verify the exact outgoing buffer once.
            val bytes = when (f) {
                server.parts[1] -> delta.targetCatalog
                server.parts[6] -> delta.target
                else -> reader.readPayload(f)
            }
            f.verify(bytes)
            if (i == 0) {
                progress("전송 전 워치 배터리 확인 중…")
                io.requireUpdatePower()
                io.batch(INCOMING, delta.bytes.toInt())
            }
            io.send("$INCOMING/${f.name}", bytes) { done ->
                val percent = ((sent + done) * 100 / delta.bytes).toInt()
                if (percent != lastPercent || done == bytes.size) {
                    progress("DB 전송 $percent%  (${i + 1}/${delta.files.size})\n${f.name}")
                    lastPercent = percent
                }
            }
            sent += bytes.size
        }
        check(reader.metadata().latest == server.latest) { "전송 중 SERVER 변경됨. 적용 요청을 중단했습니다." }
        val id = SecureRandom().nextInt().let { if (it == 0) 1 else it }
        val pending = PendingUpdate(RequestId(id, delta.from, delta.db.release), delta.target, System.currentTimeMillis())
        io.batch(UPDATE, 28)
        save(pending)
        io.send("$UPDATE/request.dat", pending.packet())
        awaitResult(pending)
    }

    // A disconnect after the final stream is ambiguous. Resume polling, never replay the request.
    fun awaitResult(pending: PendingUpdate) {
        val start = System.nanoTime()
        var seen = false
        var missingMs = 0L
        var pollMs = 500L
        progress("워치에서 적용 결과 확인 중…")
        while (true) {
            pause(pollMs)
            val seconds = (System.nanoTime() - start) / 1_000_000_000
            check(seconds < 3600) { "워치 처리 대기 시간 초과. DB 업데이트를 눌러 결과를 다시 확인하세요." }
            val result = status()
            if (result?.state == 7) result.failure()
            if (result == null || result.key != pending.key) {
                // Preserve the previous missing-response windows even when polling faster.
                missingMs += pollMs
                val graceMs = if (seen) 50_000L else 15_000L
                if (missingMs < graceMs) {
                    pollMs = minOf(graceMs - missingMs, if (seen) 5000L else 1500L)
                    continue
                }
                val now = active()
                if (result?.state !in 1..2 && System.currentTimeMillis() - pending.started >= 60_000L &&
                    (parseRelease(now).number == pending.key.base || now.contentEquals(pending.release))) save(null)
                error("일치하는 워치 응답이 없습니다. 현재 릴리즈 ${parseRelease(now).number}. DB 업데이트로 다시 확인하세요.")
            }
            missingMs = 0L
            seen = true
            when (result.state) {
                1, 2 -> {
                    // Catch short updates promptly, then limit BLE traffic on long installs.
                    pollMs = when {
                        seconds < 10 -> 1000L
                        seconds < 60 -> 2000L
                        else -> 5000L
                    }
                    val stage = if (result.state == 1) "검사" else "적용"
                    progress("워치 DB $stage 중  ${seconds / 60}분 ${seconds % 60}초\nBLE 연결을 유지하세요.")
                }
                3 -> {
                    check(result.detail == 0 && active().contentEquals(pending.release)) {
                        "완료 응답과 워치 active.dat가 일치하지 않습니다."
                    }
                    save(null)
                    return
                }
                else -> {
                    save(null)
                    result.failure()
                }
            }
        }
    }
}
