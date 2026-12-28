package com.mw.update4g17k

import android.content.ContentResolver
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import java.io.DataInputStream
import java.text.Normalizer
import java.util.Locale

// The watch multiplies the batch size by 100 in a UInt32 progress calculation.
private const val MAX_SONG = 40 * 1024 * 1024
internal const val MUSIC_DIR = "/music"

internal fun musicName(raw: String): String {
    val name = Normalizer.normalize(raw, Normalizer.Form.NFC)
    require(name.endsWith(".mp3", ignoreCase = true) && !name.startsWith('.') &&
        name == name.trim() && name.dropLast(4).isNotBlank() &&
        name.none { it.isISOControl() || it in "/\\:*?\"<>|" }) {
        "MP3 파일 이름을 확인하세요.\n$raw"
    }
    // The player requires name length + 12 < 81, including the extension.
    require(name.toByteArray(Charsets.UTF_8).size <= 68) {
        "파일명을 확장자 포함 68바이트 이내로 줄여 주세요.\n$name"
    }
    return name
}

internal data class Song(val uri: Uri, val name: String, val size: Int)

private fun ContentResolver.openSong(uri: Uri) =
    checkNotNull(openInputStream(uri)) { "선택한 음악 파일을 열 수 없습니다." }

internal fun ContentResolver.songs(uris: List<Uri>): List<Song> {
    val names = mutableSetOf<String>()
    return uris.distinct().map { uri ->
        require(uri.scheme == ContentResolver.SCHEME_CONTENT) { "시스템 파일 선택기에서 MP3를 선택하세요." }
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val (raw, length) = query(uri, columns, null, null, null)?.use { cursor ->
            check(cursor.moveToFirst()) { "음악 파일을 찾을 수 없습니다." }
            val index = cursor.getColumnIndex(OpenableColumns.SIZE)
            val title = cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
            checkNotNull(title) { "파일명이 없습니다." } to
                if (index < 0 || cursor.isNull(index)) -1L else cursor.getLong(index)
        } ?: error("음악 파일 정보를 읽을 수 없습니다.")
        val name = musicName(raw)
        require(names.add(name.lowercase(Locale.ROOT))) { "같은 이름의 곡을 함께 보낼 수 없습니다.\n$name" }
        val size = if (length >= 0) length else openSong(uri).use { input ->
            val buffer = ByteArray(32768)
            var total = 0L
            while (total <= MAX_SONG) {
                val count = input.read(buffer)
                if (count <= 0) break
                total += count
            }
            total
        }
        require(size in 1L..MAX_SONG.toLong()) { "빈 파일 또는 40 MiB 초과 파일입니다.\n$name" }
        Song(uri, name, size.toInt())
    }
}

// Check the exact outgoing buffer without creating a second copy or a temporary file.
private fun checkMp3(bytes: ByteArray) {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(object : MediaDataSource() {
            override fun getSize() = bytes.size.toLong()
            override fun close() = Unit
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                if (size == 0) return 0
                if (position < 0 || position >= bytes.size) return -1
                val start = position.toInt()
                val count = minOf(size, bytes.size - start)
                bytes.copyInto(buffer, offset, start, start + count)
                return count
            }
        })
        check(extractor.trackCount == 1 &&
            extractor.getTrackFormat(0).getString(MediaFormat.KEY_MIME) == "audio/mpeg")
    } catch (e: Exception) {
        throw IllegalArgumentException("재생 가능한 MP3 형식인지 확인하세요.", e)
    } finally {
        extractor.release()
    }
}

// Like OTA, keep the worker independent of Activity recreation.
internal object MusicTransfer {
    @Volatile var state: FirmwareOta.State? = null
        private set

    private var library: WatchMusic? = null

    @Synchronized fun consume(result: FirmwareOta.State): WatchMusic? {
        if (state !== result || result.running) return null
        state = null
        return library.also { library = null }
    }

    // Use the same worker lifecycle and file lock as downloads, including across rotation.
    @Synchronized fun manage(address: String, selection: List<String> = emptyList()) {
        check(state == null && FirmwareOta.state == null && FaceTransfer.state == null)
        val selected = selection.toList()
        state = FirmwareOta.State("워치 음악 목록 확인 중…", true)
        kotlin.concurrent.thread(name = "g17k-music-management") {
            val result = try {
                val names = UpdaterBleService.withWatch { device, io ->
                    check(device == address) { "워치가 변경되었습니다. 다시 선택하세요." }
                    if (selected.isEmpty()) io.watchSongs()
                    else io.removeSongs(selected) { state = FirmwareOta.State(it, true) }
                }
                library = WatchMusic(address, names)
                if (selected.isEmpty()) "워치 음악 · ${names.size}곡"
                else "${selected.size}곡 삭제 완료 · 남은 ${names.size}곡"
            } catch (e: Exception) {
                val reason = if (e is SecurityException) "블루투스 연결 권한을 확인하세요."
                    else e.message ?: "워치 통신 오류"
                if (selected.isEmpty()) "음악 목록 조회 실패\n$reason"
                else "$reason\n\n워치 음악 목록을 다시 확인하세요."
            }
            state = FirmwareOta.State(result, false)
        }
    }

    @Synchronized fun start(resolver: ContentResolver, address: String, songs: List<Song>) {
        check(state == null && FirmwareOta.state == null && songs.isNotEmpty())
        state = FirmwareOta.State("음악 전송 준비 중…", true)
        kotlin.concurrent.thread(name = "g17k-music") {
            var completed = 0
            val result = try {
                UpdaterBleService.withWatch { device, io ->
                    check(device == address) { "워치가 변경되었습니다. 다시 선택하세요." }
                    songs.forEachIndexed { index, song ->
                        sendOne(resolver, io, song, index + 1, songs.size)
                        completed++
                    }
                }
                "음악 다운로드 완료 · ${completed}곡\n워치 음악 화면을 다시 열고 로컬 음악을 선택하세요."
            } catch (e: Exception) {
                val reason = if (e is SecurityException) "블루투스 및 파일 접근 권한을 확인하세요."
                    else e.message ?: "파일을 읽거나 전송할 수 없습니다."
                "음악 전송 중단 · 저장 확인 완료 $completed / ${songs.size}곡\n" +
                    (songs.getOrNull(completed)?.name ?: "") + "\n$reason"
            }
            state = FirmwareOta.State(result, false)
        }
    }

    private fun sendOne(resolver: ContentResolver, io: DbIo, song: Song, index: Int, count: Int) {
        val path = "$MUSIC_DIR/${musicName(song.name)}"
        val detail = "\n$index / $count 곡  ·  ${song.name}"
        state = FirmwareOta.State("MP3 확인 중…$detail", true)
        val runtime = Runtime.getRuntime()
        check(runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory() >
            song.size * 2L + 8L * 1024 * 1024) { "스마트폰 메모리가 부족합니다." }
        val bytes = ByteArray(song.size)
        DataInputStream(resolver.openSong(song.uri)).use {
            it.readFully(bytes)
            check(it.read() == -1) { "선택한 파일의 크기가 변경됐습니다." }
        }
        checkMp3(bytes)
        io.requireUpdatePower()
        var last = -1
        fun progress(stage: String, done: Int) {
            val percent = (100L * done / bytes.size).toInt()
            if (percent != last) {
                last = percent
                state = FirmwareOta.State("$stage  $percent%$detail", true)
            }
        }
        progress("워치로 전송", 0)
        io.batch(MUSIC_DIR, bytes.size)
        io.send(path, bytes) { progress("워치로 전송", it) }
        state = FirmwareOta.State("워치 저장 확인 중…$detail", true)
        io.verifyMusic(path, bytes)
    }
}
