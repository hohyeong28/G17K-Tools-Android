package com.mw.update4g17k

import java.io.File
import java.io.IOException
import java.io.FileOutputStream
import java.util.Locale

internal data class FavoriteEntry(val name: String, val number: String) {
    // Never include a contact in diagnostics or an exception message.
    override fun toString() = "FavoriteEntry(***)"
}

internal object FavoriteBook {
    const val MAX = 50
    const val NAME = 24
    const val PHONE = 16
    private const val SIZE = NAME + PHONE

    fun entry(name: String, number: String): FavoriteEntry {
        val clean = name.trim()
        require(clean.isNotEmpty() && clean.none { it.isISOControl() }) { "이름을 입력하세요." }
        require(clean.encodeToByteArray(throwOnInvalidSequence = true).size <= NAME) {
            "이름을 24바이트 이내로 줄여 주세요. 한글은 최대 8자입니다."
        }
        return FavoriteEntry(clean, normalizeWatchPhone(number, PHONE))
    }

    // Each G17K CONTACT record has a 24-byte UTF-8 name and a 16-byte phone field.
    // Pad each field separately and reject overflow instead of clipping a phone or a glyph.
    fun encode(rows: List<FavoriteEntry>): ByteArray {
        require(rows.size <= MAX) { "최대 50명까지 등록할 수 있습니다." }
        val data = ByteArray(rows.size * SIZE)
        val numbers = hashSetOf<String>()
        rows.forEachIndexed { i, row ->
            val value = entry(row.name, row.number)
            require(numbers.add(value.number)) { "같은 전화번호가 이미 등록되어 있습니다." }
            value.name.toByteArray().copyInto(data, i * SIZE)
            value.number.toByteArray().copyInto(data, i * SIZE + NAME)
        }
        return data
    }

    fun decode(bytes: ByteArray): List<FavoriteEntry> {
        require(bytes.size <= SIZE * MAX && bytes.size % SIZE == 0)
        fun field(offset: Int, length: Int) = bytes.decodeToString(offset, offset + length,
            throwOnInvalidSequence = true).trimEnd('\u0000')
        val rows = List(bytes.size / SIZE) { i ->
            val start = i * SIZE
            entry(field(start, NAME), field(start + NAME, PHONE))
        }
        require(encode(rows).contentEquals(bytes))
        return rows
    }
}

// Private to this install and watch (under noBackupFilesDir). A successful stream is
// the last list sent, never evidence that the same list is still on the watch.
internal class FavoriteHistory(dir: File, address: String) {
    private val id = address.replace(":", "").uppercase(Locale.ROOT).also {
        require(it.matches(Regex("[0-9A-F]{12}"))) { "워치 주소를 확인하세요." }
    }
    private val sent = File(dir, "favorites_$id.sent")
    private val pending = File(dir, "favorites_$id.pending")
    private val temp = File(dir, "favorites_$id.new")
    private fun read(target: File): List<FavoriteEntry>? {
        val file = if (target.exists()) target else previousPrivateFile(target)
        if (!file.exists()) return null
        require(file.length() <= 2000L)
        return FavoriteBook.decode(file.readBytes())
    }
    fun last() = read(sent)
    fun unfinished() = read(pending)

    fun transfer(rows: List<FavoriteEntry>, send: (ByteArray) -> Unit) {
        val bytes = FavoriteBook.encode(rows)
        // The watch clears the old list as soon as the first stream chunk arrives.
        // Do not allow that step until a complete retry copy is present on disk.
        try {
            FileOutputStream(temp).use {
                it.write(bytes)
                it.fd.sync()
            }
            if (!replacePrivateFile(temp, pending)) throw IOException()
        } catch (_: IOException) {
            temp.delete()
            throw IOException("재전송 목록을 저장하지 못해 워치 전송을 시작하지 않았습니다.")
        }
        send(bytes)
        if (!replacePrivateFile(pending, sent)) {
            throw IOException("전송을 마쳤지만 휴대폰 기록을 갱신하지 못했습니다. 워치에서 목록을 확인하세요.")
        }
    }

    fun forget() {
        for (file in listOf(temp, pending, sent, previousPrivateFile(pending), previousPrivateFile(sent))) {
            check(!file.exists() || file.delete()) { "휴대폰의 연락처 전송 기록을 지우지 못했습니다." }
        }
    }
}
