package com.mw.update4g17k

import com.szabh.smable3.entity.DeleteFileTransfer
import com.szabh.smable3.entity.SearchFileTransfer

internal data class WatchMusic(val address: String, val names: List<String>)

// 0x0629 QUERY compares the last three bytes literally. ALL would include directories.
private val extensions = listOf("mp3", "MP3", "Mp3", "mP3")
private const val MAX_RECORD = 80 // G17K truncates longer directory entries here.
private const val LIST_ERROR = "워치 음악 목록을 확인할 수 없습니다. 다시 조회하세요."

internal fun musicQuery(extension: String, more: Boolean): ByteArray {
    require(extension in extensions)
    return SearchFileTransfer(0, if (more) 1 else 0, extension, MUSIC_DIR).toByteArray()
}

// Never normalize or trim a remote name into the name of a different file.
private fun selectable(name: String) =
    name.toByteArray().size < MAX_RECORD && name == name.trim() &&
        !name.startsWith('.') && name.dropLast(4).isNotBlank() &&
        name.endsWith(".mp3", ignoreCase = true) &&
        name.none { it.isISOControl() || it in "/\\:*?\"<>|\uFFFD" ||
            it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' }

internal fun musicDelete(name: String): ByteArray {
    require(selectable(name)) { "삭제할 수 없는 음악 파일명입니다." }
    // Type 1 is a single file. The SDK default (0) is recursive directory deletion.
    return DeleteFileTransfer(1, "$MUSIC_DIR/$name").toByteArray()
}

// Each regular record starts with its UTF-8 byte count. When a record does not fit,
// V011 carries its bytes to the next page WITHOUT its length. The SDK's decoded
// list loses that name, so use the raw bytes retained on BleMapFileList.
private fun decodePage(bytes: ByteArray, extension: String, more: Boolean): List<String> {
    if (bytes.size == 1 && bytes[0] == 0.toByte()) return emptyList()
    fun record(start: Int, end: Int): String? {
        if (end - start !in 3..MAX_RECORD || end > bytes.size) return null
        val name = String(bytes, start, end - start, Charsets.UTF_8)
        return name.takeIf { it.endsWith(extension) && '\uFFFD' !in it && it.none(Char::isISOControl) }
    }
    fun records(from: Int): List<String>? {
        val names = mutableListOf<String>()
        var pos = from
        while (pos < bytes.size) {
            val size = bytes[pos++].toInt() and 255
            names += record(pos, pos + size) ?: return null
            pos += size
        }
        return names
    }
    if (!more) return records(0) ?: error(LIST_ERROR)
    // If only the carried name remained, it is immediately followed by EOF.
    if (bytes.last() == 0.toByte()) return listOf(record(0, bytes.lastIndex) ?: error(LIST_ERROR))
    for (end in 3..minOf(MAX_RECORD, bytes.lastIndex)) {
        val first = record(0, end) ?: continue
        val rest = records(end) ?: continue
        return listOf(first) + rest
    }
    error(LIST_ERROR)
}

internal fun DbIo.watchSongs(): List<String> {
    val names = sortedSetOf(String.CASE_INSENSITIVE_ORDER)
    for (extension in extensions) {
        // Drain the directory through the zero terminator before another command.
        val pages = mutableListOf<ByteArray>()
        do {
            check(pages.size < 1024) { LIST_ERROR }
            val page = musicPage(extension, pages.isNotEmpty())
            check(page.isNotEmpty()) { LIST_ERROR }
            pages += page
        } while (page.last() != 0.toByte())
        pages.forEachIndexed { index, page ->
            for (name in decodePage(page, extension, index != 0)) {
                if (selectable(name)) check(names.add(name)) { LIST_ERROR }
            }
        }
    }
    return names.toList()
}

internal fun DbIo.removeSongs(selection: List<String>, status: (String) -> Unit): List<String> {
    require(selection.isNotEmpty() && selection.all(::selectable) && selection.distinct().size == selection.size)
    val before = watchSongs().toSet()
    check(before.containsAll(selection)) { "워치의 곡 목록이 바뀌었습니다. 다시 선택하세요." }
    val accepted = mutableSetOf<String>()
    for (name in selection) {
        status("워치 음악 삭제 중…  ${accepted.size + 1} / ${selection.size}곡\n$name")
        if (!deleteSong(name)) break
        accepted += name
    }
    status("워치 음악 목록을 다시 확인하는 중…")
    val after = watchSongs()
    check(after.toSet() == before - accepted) {
        "워치의 삭제 응답과 남은 곡 목록이 일치하지 않습니다. 목록을 다시 확인하세요."
    }
    check(accepted.size == selection.size) {
        "삭제 중단 · ${accepted.size} / ${selection.size}곡 삭제 확인\n" +
            "삭제 실패 · ${selection[accepted.size]}\n워치 음악 재생을 중지하고 음악 화면을 닫은 후 다시 시도하세요."
    }
    return after
}
