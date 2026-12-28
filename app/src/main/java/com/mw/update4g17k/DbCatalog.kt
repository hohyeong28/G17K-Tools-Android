package com.mw.update4g17k

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32

internal fun Int.six() = toString().padStart(6, '0')
internal fun ByteArray.crc(start: Int = 0, end: Int = size) =
    CRC32().apply { update(this@crc, start, end - start) }.value
internal fun ByteArray.hex() = buildString {
    val digits = "0123456789abcdef"
    for (b in this@hex) {
        append(digits[(b.toInt() and 255) shr 4])
        append(digits[b.toInt() and 15])
    }
}
internal fun ByteArray.little() = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
private fun ByteBuffer.uint() = int.toLong() and 0xffffffffL
private fun ByteBuffer.bytes(n: Int) = ByteArray(n).also { get(it) }

internal data class DbFile(val path: String, val version: Int, val size: Long, val crc: Long, val sha: String) {
    val name get() = path.substringAfterLast('/')
    fun verify(data: ByteArray) {
        check(size == data.size.toLong() && data.crc() == crc &&
            sha == MessageDigest.getInstance("SHA-256").digest(data).hex()) { "$path 크기 또는 체크섬 불일치" }
    }
}

internal data class DbRelease(val number: Int, val parts: Map<Int, DbFile>) {
    val catalog get() = parts.getValue(1)
    fun checkWatchPaths() {
        val expected = listOf("catalog_#.dat", "nation_boundary_#.dat",
            "ndb/KOR_#.ndb", "ndb/SEA_#.ndb", "ndb/JPN_#.ndb")
        for ((slot, part) in parts) {
            check(part.path == expected[slot - 1].replace("#", part.version.six())) {
                "WATCH용 릴리즈 경로 오류 (항목 $slot)"
            }
        }
    }
}

internal fun parseRelease(file: ByteArray): DbRelease {
    val b = file.little()
    check(file.size in 80..512 && String(b.bytes(4), Charsets.US_ASCII) == "BNTR" &&
        b.short.toInt() == 1 && b.short.toInt() == 80) { "지원하지 않는 워치 DB 파일입니다." }
    val release = b.int
    check(release in 1..999999 && b.int == 5 && b.int == 80 && b.int == file.size &&
        b.uint() == file.crc(80)) { "워치 DB 헤더 또는 CRC32 오류" }
    b.position(80)
    val parts = mutableMapOf<Int, DbFile>()
    repeat(5) {
        check(b.remaining() >= 50) { "워치 DB 항목이 잘렸습니다." }
        val type = b.get().toInt()
        val region = b.get().toInt()
        val slot = when {
            type in 1..2 && region == 0 -> type
            type == 3 && region in 1..3 -> 2 + region
            else -> error("워치 DB 항목 형식 오류")
        }
        check(slot !in parts && b.short.toInt() == 0) { "워치 DB 항목 오류" }
        val version = b.int
        val size = b.uint()
        val crc = b.uint()
        val sha = b.bytes(32).hex()
        val length = b.short.toInt()
        check(version in 1..999999 && (slot != 1 || version == release) &&
            size > 0 && length in 1..b.remaining()) { "워치 DB 버전 또는 길이 오류" }
        parts[slot] = DbFile(String(b.bytes(length), Charsets.US_ASCII), version, size, crc, sha)
    }
    check(!b.hasRemaining()) { "워치 DB 파일 길이 오류" }
    return DbRelease(release, parts)
}

private data class CatalogRow(val file: DbFile, val record: String)
private fun DbRelease.rows(data: ByteArray): Map<Long, CatalogRow> {
    val b = data.little()
    check(data.size >= 96 && String(b.bytes(4), Charsets.US_ASCII) == "BNTC" &&
        b.short.toInt() == 1 && b.short.toInt() == 96 && b.int == number) { "카탈로그 헤더 오류" }
    val count = b.int
    check(count > 0 && 96L + count * 64L == data.size.toLong() && b.int == 64 &&
        b.int == 96 && b.int == data.size && b.uint() == data.crc(96)) { "카탈로그 길이 또는 CRC 오류" }
    val result = mutableMapOf<Long, CatalogRow>()
    var previous = 0L
    repeat(count) {
        b.position(96 + 64 * it)
        val record = b.bytes(64)
        val row = record.little()
        val id = row.uint()
        check(id > previous && row.get().toInt() in 1..2 && row.get().toInt() in 1..3 &&
            row.short.toInt() == 1) { "골프장 ID 순서 또는 형식 오류" }
        previous = id
        val version = row.int
        row.position(24)
        val size = row.uint()
        check(version in 1..999999 && size >= 128) { "골프장 $id 버전 또는 크기 오류" }
        val key = id.toString()
        val path = "gdb/${key.take(2)}/${key.take(4)}/${key}_${version.six()}.gdb"
        result[id] = CatalogRow(DbFile(path, version, size, row.uint(), row.bytes(32).hex()), record.hex())
    }
    return result
}

internal data class Delta(
    val base: ByteArray, val db: PhoneDb, val files: List<DbFile>, val target: ByteArray,
    val targetCatalog: ByteArray, val manifestSha: String
) {
    val from = parseRelease(base).number
    val bytes = files.sumOf { it.size }
    init {
        check(bytes in 1..Int.MAX_VALUE.toLong() && files.map { it.name }.distinct().size == files.size) {
            "전송 용량 초과 또는 파일명 중복"
        }
    }
}

internal fun planDelta(base: ByteArray, catalog: ByteArray, server: ServerInfo, reader: BntReader): Delta {
    val old = parseRelease(base).also { it.checkWatchPaths() }
    val release = server.parts[6] ?: error("WATCH 릴리즈 누락. 새 DB 생성기의 누적 SERVER를 확인하세요.")
    val target = reader.readPayload(release)
    val next = parseRelease(target).also { it.checkWatchPaths() }
    check(next.number == server.db.release && next.number > old.number) { "대상 릴리즈 오류" }
    val changed = mutableListOf<DbFile>()
    for (slot in listOf(3, 4, 5, 2, 1)) {
        val a = old.parts.getValue(slot)
        val b = next.parts.getValue(slot)
        val source = server.parts.getValue(slot)
        check(source.copy(path = b.path) == b && source.name == b.name) { "SERVER와 WATCH 정보 불일치 ${b.name}" }
        check(b.version > a.version || a == b) { "구성 파일 버전 충돌 ${b.name}" }
        if (b != a) changed.add(source)
    }
    val prior = old.rows(catalog)
    val targetCatalog = reader.readPayload(server.parts.getValue(1))
    val latest = next.rows(targetCatalog)
    check(latest.keys.containsAll(prior.keys) && latest.size == server.db.courses.size) {
        "삭제된 골프장 또는 카탈로그 수량 불일치"
    }
    val courses = server.db.courses.filter { club ->
        val row = latest[club.id] ?: error("카탈로그에서 ${club.id} 누락")
        check(row.file == server.gdb[club.id]) { "카탈로그와 manifest 불일치 ${club.id}" }
        val was = prior[club.id]
        check(was == null || row == was || row.file.version > was.file.version) { "골프장 버전 충돌 ${club.id}" }
        row != was
    }
    val files = courses.map { server.gdb.getValue(it.id) } + changed + release
    return Delta(base, server.db.copy(courses = courses), files, target, targetCatalog,
        server.latest.get("manifest_sha256").asString)
}
