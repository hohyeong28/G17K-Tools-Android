package com.mw.update4g17k

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Single file channel shared by the SDK's AGPS stream and DB updates. */
internal class WatchFiles(private val replyTimeoutMs: Long = 10_000L) {
    companion object {
        // The G17K file service prepends /fat1.
        const val PATH = "/golf/active.dat"
    }

    private sealed class Reply {
        class FaceIds(val ids: List<Int>?) : Reply()
        class UiVersion(val version: String?) : Reply()
        class Firmware(val version: String) : Reply()
        class Stream(val ok: Boolean, val code: Int, val total: Int, val done: Int) : Reply()
        class Power(val percent: Int) : Reply()
        class Write(val state: Int) : Reply()
        class Progress(val ok: Boolean, val code: Int, val total: Int, val done: Int) : Reply()
        class MusicPage(val bytes: ByteArray) : Reply()
        class SongDeleted(val state: Int) : Reply()
        class Path(val state: Int) : Reply()
        class Data(val size: Int, val offset: Int, val bytes: ByteArray) : Reply()
        class Failure(val reason: String) : Reply()
    }

    private class Read {
        val replies = LinkedBlockingQueue<Reply>()
        val facePending = java.util.concurrent.atomic.AtomicBoolean(false)
        val uiPending = java.util.concurrent.atomic.AtomicBoolean(false)
        val versionPending = java.util.concurrent.atomic.AtomicBoolean(false)
        val powerPending = java.util.concurrent.atomic.AtomicBoolean(false)
        val pagePending = java.util.concurrent.atomic.AtomicBoolean(false)
        val deletePending = java.util.concurrent.atomic.AtomicBoolean(false)
        @Volatile var sendingFace = false
        @Volatile var sendingOta: OtaKind? = null
        var streamComplete = false
        @Volatile var cancelled = false
    }

    @Volatile private var pending: Read? = null
    @Volatile var agpsRunning = false
        private set
    private var deferredAgps: (() -> Unit)? = null
    private var reconnectRequired = false

    @Synchronized fun startAgps(retry: () -> Unit): Boolean {
        if (pending != null) {
            deferredAgps = retry
            return false
        }
        if (agpsRunning) return false
        agpsRunning = true
        return true
    }

    @Synchronized fun endAgps() { agpsRunning = false }

    // Serialize the short SDK enqueue with acquisition of the file channel.
    @Synchronized fun sendIfIdle(send: () -> Boolean): Boolean {
        if (pending != null || agpsRunning || reconnectRequired) return false
        return send()
    }

    @Synchronized fun sessionChanged() {
        deferredAgps = null
        reconnectRequired = false
        pending?.let {
            it.cancelled = true
            it.replies.offer(Reply.Failure("워치 연결이 변경되었습니다."))
        }
    }

    fun uiVersionReply(version: String?) {
        val request = pending ?: return
        if (request.uiPending.compareAndSet(true, false)) {
            request.replies.offer(Reply.UiVersion(version))
        }
    }

    fun firmwareReply(version: String?) {
        val request = pending ?: return
        if (request.versionPending.compareAndSet(true, false)) {
            request.replies.offer(if (version == null) Reply.Failure("펌웨어 버전 조회 실패. 다시 연결하세요.")
                else Reply.Firmware(version.trim()))
        }
    }

    fun faceIdsReply(ids: List<Int>?) {
        val request = pending ?: return
        if (request.facePending.compareAndSet(true, false)) request.replies.offer(Reply.FaceIds(ids?.toList()))
    }

    fun faceProgress(ok: Boolean, code: Int, total: Int, done: Int) {
        val request = pending ?: return
        if (request.sendingFace) request.replies.offer(Reply.Stream(ok, code, total, done))
    }

    fun otaProgress(ok: Boolean, code: Int, total: Int, done: Int, kind: OtaKind = OtaKind.FIRMWARE) {
        val request = pending ?: return
        if (request.sendingOta == kind) request.replies.offer(Reply.Stream(ok, code, total, done))
    }

    fun powerReply(percent: Int?) {
        val request = pending ?: return
        if (request.powerPending.compareAndSet(true, false)) {
            request.replies.offer(if (percent == null) Reply.Failure("워치 배터리 조회 실패. 다시 연결하세요.")
                else Reply.Power(percent))
        }
    }

    fun pathReply(state: Int) { pending?.replies?.offer(Reply.Path(state)) }
    fun dataReply(size: Int, offset: Int, bytes: ByteArray) {
        pending?.replies?.offer(Reply.Data(size, offset, bytes.copyOf()))
    }
    fun failed(reason: String) { pending?.replies?.offer(Reply.Failure(reason)) }

    internal class Commands(
        val connected: () -> Boolean,
        val select: (String) -> Boolean,
        val read: (Int) -> Boolean,
        val create: (String, Int) -> Boolean,
        val prepare: (String, ByteArray) -> Boolean,
        val stream: (ByteArray) -> Boolean,
        val readPower: () -> Boolean = { false },
        val readFirmware: () -> Boolean = { false },
        val ota: (ByteArray) -> Boolean = { false },
        val readUiVersion: () -> Boolean = { false },
        val ui: (ByteArray) -> Boolean = { false },
        val face: (ByteArray) -> Boolean = { false },
        val readFaces: () -> Boolean = { false },
        val queryMusic: (ByteArray) -> Boolean = { false },
        val deleteMusic: (ByteArray) -> Boolean = { false }
    )

    fun musicPageReply(bytes: ByteArray?) {
        val request = pending ?: return
        if (request.pagePending.compareAndSet(true, false)) {
            request.replies.offer(Reply.MusicPage(bytes?.copyOf() ?: byteArrayOf()))
        }
    }

    fun songDeletedReply(state: Int) {
        val request = pending ?: return
        if (request.deletePending.compareAndSet(true, false)) request.replies.offer(Reply.SongDeleted(state))
    }

    fun writeReply(state: Int) { pending?.replies?.offer(Reply.Write(state)) }
    fun progress(ok: Boolean, code: Int, total: Int, done: Int) {
        pending?.replies?.offer(Reply.Progress(ok, code, total, done))
    }

    /** The same GATT connection and file channel must cover the whole transaction. */
    fun <T> session(sdk: Commands, action: (DbIo) -> T): T {
        val request = Read()
        synchronized(this) {
            check(sdk.connected()) { "먼저 워치를 연결하세요." }
            check(!reconnectRequired) { "이전 통신이 중단됐습니다. 워치를 다시 연결하세요." }
            check(!agpsRunning) { "AGPS 전송이 끝난 후 다시 시도하세요." }
            check(pending == null) { "워치 파일 작업 중입니다." }
            pending = request
        }
        var awaiting = false
        fun guard() {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            check(!request.cancelled && sdk.connected()) { "워치 연결이 변경되었습니다." }
        }
        fun receive(stage: String): Reply {
            awaiting = true
            val reply = request.replies.poll(replyTimeoutMs, TimeUnit.MILLISECONDS)
                ?: error("$stage 응답 시간 초과. 워치를 다시 연결하세요.")
            // The watch can disconnect immediately after queuing the final stream notification.
            if (reply !is Reply.Stream) guard()
            if (reply is Reply.Failure) error(reply.reason)
            awaiting = false
            return reply
        }
        val io = object : DbIo {
            override fun readFaceIds(): List<Int> {
                guard()
                request.facePending.set(true)
                try {
                    check(sdk.readFaces()) { "등록 목록 요청 실패" }
                    val ids = (receive("워치 페이스 조회") as? Reply.FaceIds)?.ids ?: error("등록 목록 조회 실패")
                    return ids
                } finally {
                    request.facePending.set(false)
                }
            }

            override fun hasFace(id: Int) = id in readFaceIds()

            override fun sendFace(bytes: ByteArray, progress: (Int) -> Unit) {
                val slots = FaceSlots(readFaceIds())
                check(slots.count < FaceSlots.LIMIT) {
                    "나만의 워치 페이스는 최대 ${FaceSlots.LIMIT}개까지 등록할 수 있습니다.\n워치에서 기존 페이스를 삭제한 후 다시 시도하세요."
                }
                request.sendingFace = true
                try {
                    sendStream("워치 페이스", bytes, sdk.face, progress)
                } finally {
                    request.sendingFace = false
                }
            }

            override fun sendOta(kind: OtaKind, bytes: ByteArray, progress: (Int) -> Unit) {
                request.sendingOta = kind
                try {
                    sendStream(kind.label, bytes, if (kind == OtaKind.UI) sdk.ui else sdk.ota, progress)
                } finally {
                    request.sendingOta = null
                }
            }

            private fun sendStream(label: String, bytes: ByteArray, send: (ByteArray) -> Boolean,
                                   progress: (Int) -> Unit) {
                guard()
                check(bytes.isNotEmpty())
                check(send(bytes)) { "$label 전송 요청 실패" }
                var total = 0
                var done = 0
                var last = -1
                do {
                    val p = receive("$label 전송") as? Reply.Stream ?: error("$label 응답 오류")
                    if (total == 0) total = p.total
                    check(p.ok && total > 0 && p.total == total && p.done in done..total) {
                        "$label 전송 실패 (오류 ${p.code}, ${p.done}/${p.total})"
                    }
                    done = p.done
                    val percent = (100L * done / total).toInt()
                    if (percent != last) progress(percent)
                    last = percent
                } while (done < total)
                request.streamComplete = true
            }

            override fun firmwareVersion(verification: Boolean): String {
                guard()
                request.versionPending.set(true)
                try {
                    check(sdk.readFirmware()) { "워치 펌웨어 버전 조회 요청 실패" }
                    // Only post-OTA reads can be repeated on this same session.
                    // All write operations and normal queries retain the timeout guard.
                    val reply = if (verification) {
                        val result = request.replies.poll(replyTimeoutMs, TimeUnit.MILLISECONDS)
                        guard()
                        if (result is Reply.Failure) error(result.reason)
                        result ?: error("워치 펌웨어 버전 응답 시간 초과")
                    } else receive("워치 펌웨어 버전")
                    val version = (reply as? Reply.Firmware)?.version
                    check(!version.isNullOrBlank()) { "워치 펌웨어 버전을 확인할 수 없습니다." }
                    return version
                } finally {
                    request.versionPending.set(false)
                }
            }

            // Optional 0x0217 runs last. An unsupported key must not lock the OTA/DB channel.
            override fun uiVersion(): String? {
                guard()
                request.uiPending.set(true)
                try {
                    if (!sdk.readUiVersion()) return null
                    val reply = request.replies.poll(replyTimeoutMs, TimeUnit.MILLISECONDS)
                    guard()
                    if (reply is Reply.Failure) error(reply.reason)
                    return (reply as? Reply.UiVersion)?.version
                } finally {
                    request.uiPending.set(false)
                }
            }

            override fun batteryPercent(): Int {
                guard()
                request.powerPending.set(true)
                try {
                    check(sdk.readPower()) { "워치 배터리 조회 실패. 다시 시도하세요." }
                    val power = (receive("워치 배터리") as? Reply.Power)?.percent
                    check(power != null && power in 0..100) { "워치 배터리 잔량을 확인할 수 없습니다." }
                    return power
                } finally {
                    request.powerPending.set(false)
                }
            }

            override fun musicPage(extension: String, more: Boolean): ByteArray {
                guard()
                request.pagePending.set(true)
                try {
                    check(sdk.queryMusic(musicQuery(extension, more))) { "워치 음악 목록 요청 실패" }
                    return (receive("워치 음악 목록") as? Reply.MusicPage)?.bytes ?: error("워치 음악 목록 응답 오류")
                } finally {
                    request.pagePending.set(false)
                }
            }

            override fun deleteSong(name: String): Boolean {
                guard()
                request.deletePending.set(true)
                try {
                    check(sdk.deleteMusic(musicDelete(name))) { "워치 음악 삭제 요청 실패" }
                    val result = receive("워치 음악 삭제") as? Reply.SongDeleted ?: error("워치 음악 삭제 응답 오류")
                    return result.state == 0
                } finally {
                    request.deletePending.set(false)
                }
            }

            // Read through EOF so the firmware releases the selected file before the next song.
            override fun verifyMusic(path: String, expected: ByteArray) {
                require(expected.isNotEmpty())
                guard()
                check(sdk.select(path)) { "$path 저장 경로 요청 실패" }
                val ready = receive(path) as? Reply.Path ?: error("워치 경로 응답 오류")
                check(ready.state == 0) { "$path 저장 확인 실패 (상태 ${ready.state})" }
                var offset = (expected.size - 512).coerceAtLeast(0)
                while (offset < expected.size) {
                    guard()
                    check(sdk.read(offset)) { "$path 저장 확인 요청 실패" }
                    val chunk = receive(path) as? Reply.Data ?: error("워치 파일 응답 오류")
                    check(chunk.size == expected.size) { "$path 저장된 음악의 크기가 다릅니다." }
                    check(chunk.offset == offset && chunk.bytes.size in 1..(expected.size - offset)) {
                        "$path 저장 확인 응답 위치 또는 길이 오류"
                    }
                    check(chunk.bytes.indices.all { chunk.bytes[it] == expected[offset + it] }) {
                        "$path 음악 파일 끝부분이 원본과 다릅니다. 다시 전송하세요."
                    }
                    offset += chunk.bytes.size
                }
            }

            override fun read(path: String, limit: Int, optional: Boolean, report: (Int, Int) -> Unit): ByteArray? {
                guard()
                check(sdk.select(path)) { "$path 경로 요청 실패" }
                val ready = receive(path) as? Reply.Path ?: error("워치 경로 응답 오류")
                if (optional && ready.state != 0) return null
                check(ready.state == 0) { "$path 읽기 불가 (상태 ${ready.state})" }
                var offset = 0
                var file = ByteArray(0)
                do {
                    guard()
                    check(sdk.read(offset)) { "$path 읽기 요청 실패" }
                    val chunk = receive(path) as? Reply.Data ?: error("워치 파일 응답 오류")
                    if (optional && offset == 0 && chunk.size == 0) return null
                    check(chunk.size in 1..limit) { "$path 크기 오류 ${chunk.size} B" }
                    if (offset == 0) file = ByteArray(chunk.size)
                    check(file.size == chunk.size && chunk.offset == offset &&
                        chunk.bytes.size in 1..(file.size - offset)) { "$path 크기 또는 수신 위치 오류" }
                    chunk.bytes.copyInto(file, offset)
                    offset += chunk.bytes.size
                    report(offset, file.size)
                } while (offset < file.size)
                return file
            }

            private fun confirm(path: String) {
                val result = receive(path) as? Reply.Write ?: error("$path 생성 응답 오류")
                check(result.state == 0) { "$path 생성 실패 (상태 ${result.state})" }
            }

            override fun batch(path: String, size: Int) {
                guard()
                check(sdk.create(path, size)) { "$path 전송 준비 실패" }
                confirm(path)
            }

            override fun send(path: String, bytes: ByteArray, report: (Int) -> Unit) {
                guard()
                check(sdk.prepare(path, bytes)) { "$path 생성 요청 실패" }
                confirm(path)
                guard()
                check(sdk.stream(bytes)) { "$path 스트림 요청 실패" }
                var done = 0
                var total = 0
                do {
                    val p = receive(path) as? Reply.Progress ?: error("$path 전송 응답 오류")
                    if (total == 0) total = p.total
                    check(p.ok && total > 0 && p.total == total && p.done in done..total) {
                        "$path 전송 오류 ${p.code} (${p.done}/${p.total})"
                    }
                    done = p.done
                    // Use the SDK's completed/total units for both packet and byte progress.
                    report((done.toLong() * bytes.size / total).toInt())
                } while (done < total)
            }
        }
        try {
            return action(io).also { if (!request.streamComplete) guard() }
        } finally {
            val retry = synchronized(this) {
                // SDK replies have no transaction ID. Do not reuse a timed-out connection.
                if (awaiting && !request.cancelled) reconnectRequired = true
                pending = null
                deferredAgps.also { deferredAgps = null }
            }
            retry?.invoke()
        }
    }
}

internal interface DbIo {
    fun readFaceIds(): List<Int>
    fun hasFace(id: Int): Boolean
    fun sendFace(bytes: ByteArray, progress: (Int) -> Unit)
    fun sendOta(kind: OtaKind, bytes: ByteArray, progress: (Int) -> Unit)
    fun uiVersion(): String?
    fun firmwareVersion(verification: Boolean = false): String
    fun batteryPercent(): Int
    fun requireUpdatePower(): Int = batteryPercent().also { power ->
        check(power > 50) {
            "워치 배터리 잔량  $power%\n\n배터리가 50% 이하이면 업데이트할 수 없습니다.\n51% 이상 충전한 후 다시 시도하세요."
        }
    }
    fun read(path: String, limit: Int, optional: Boolean = false,
             report: (Int, Int) -> Unit = { _, _ -> }): ByteArray?
    fun musicPage(extension: String, more: Boolean): ByteArray
    fun deleteSong(name: String): Boolean
    fun verifyMusic(path: String, expected: ByteArray)
    fun batch(path: String, size: Int)
    fun send(path: String, bytes: ByteArray, report: (Int) -> Unit = {})
}

// SDK MultipleFileTransferActivity uses CRC-16/XMODEM with byte-swapped output.
internal fun streamCrc(bytes: ByteArray): Int {
    var crc = 0
    for (b in bytes) {
        crc = crc xor ((b.toInt() and 255) shl 8)
        repeat(8) {
            crc = (crc shl 1) xor (if (crc and 0x8000 != 0) 0x1021 else 0)
        }
    }
    return ((crc and 255) shl 8) or ((crc ushr 8) and 255)
}
