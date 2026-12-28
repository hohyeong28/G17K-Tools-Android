package com.mw.update4g17k

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.CRC32

/** Paths are relative to SERVER. No Android dependencies, so the same checks run on desktop. */
internal class BntReader(private val open: (String) -> InputStream) {
    private val buffer = ByteArray(65536)

    private fun JsonObject.field(key: String) = get(key) ?: error("필수 항목 누락: $key")

    private fun readJson(path: String, limit: Int): JsonObject {
        val bytes = ByteArrayOutputStream()
        stream(path) { n ->
            check(bytes.size() + n <= limit) { "$path 크기 제한 초과" }
            bytes.write(buffer, 0, n)
        }
        return parse(path, bytes)
    }

    private fun parse(path: String, bytes: ByteArrayOutputStream): JsonObject {
        val json = try {
            JsonParser.parseString(bytes.toString("UTF-8")).asJsonObject
        } catch (e: RuntimeException) {
            throw IllegalArgumentException("$path JSON 오류", e)
        }
        check(json.field("database").asString == "BnTDB" && json.field("format").asString == "1.0") {
            "$path 지원하지 않는 DB 형식"
        }
        return json
    }

    private fun stream(path: String, consume: (Int) -> Unit) {
        check(path.split('/').all { it.matches(Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]*")) }) {
            "잘못된 상대 경로: $path"
        }
        open(path).use { input ->
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val n = input.read(buffer)
                if (n < 0) break
                consume(n)
            }
        }
    }

    private fun verify(path: String, size: Long, crc: Long, sha: String, copy: ByteArrayOutputStream? = null) {
        val checksum = CRC32()
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        stream(path) { n ->
            count += n
            check(count <= size) { "$path 크기 초과" }
            checksum.update(buffer, 0, n)
            digest.update(buffer, 0, n)
            copy?.write(buffer, 0, n)
        }
        check(count == size) { "$path 크기 불일치 ($count / $size)" }
        check(checksum.value == crc) { "$path CRC32 불일치" }
        val actual = digest.digest().hex()
        check(actual.equals(sha, ignoreCase = true)) { "$path SHA-256 불일치" }
    }

    private fun JsonObject.latestRelease(): Long {
        val field = field("latest_release")
        val value = if (field.isJsonPrimitive) field.asString.toLongOrNull() else null
        check(value != null && value in 1L..0xffffffffL) { "latest.json의 latest_release 값이 올바르지 않습니다." }
        return value
    }

    fun releaseNumber(): Long = readJson("latest.json", 65536).latestRelease()

    fun readPayload(file: DbFile): ByteArray {
        check(file.size in 1..(16L * 1024 * 1024)) { "BLE 단일 파일 크기 오류: ${file.path}" }
        val data = ByteArray(file.size.toInt())
        var offset = 0
        stream(file.path) { n ->
            check(n <= data.size - offset) { "${file.path} 크기 초과" }
            buffer.copyInto(data, offset, 0, n)
            offset += n
        }
        check(offset == data.size) { "${file.path} 크기 불일치" }
        return data
    }

    fun metadata(): ServerInfo {
        val latest = readJson("latest.json", 65536)
        val release = latest.latestRelease()
        check(release <= 999999L) { "전체 DB 검사에서 지원하는 릴리즈 번호 범위를 초과했습니다." }
        val version = release.toInt()
        val id = version.toString().padStart(6, '0')
        val folder = "releases/$id/"
        val path = latest.field("manifest_path").asString
        check(path == folder + "manifest.json") { "manifest 경로 불일치" }
        val size = latest.field("manifest_size").asLong
        check(size in 1L..(32L * 1024 * 1024)) { "manifest 크기 오류 (최대 32 MiB)" }
        val bytes = ByteArrayOutputStream()
        verify(path, size, latest.field("manifest_crc32").asString.toLong(16),
            latest.field("manifest_sha256").asString, bytes)
        val manifest = parse(path, bytes)
        check(manifest.field("release").asInt == version) { "릴리즈 버전 불일치" }
        val files = manifest.field("all_files").asJsonArray
        val clubs = manifest.field("counts").asJsonObject.field("golf_courses").asInt
        check(files.size() == clubs && clubs > 0) { "골프장 수와 GDB 목록 불일치" }
        val parts = manifest.field("components").asJsonObject
        val regions = parts.field("ndb").asJsonObject
        val paths = HashSet<String>()
        val components = mutableMapOf<Int, DbFile>()
        val gdb = mutableMapOf<Long, DbFile>()
        fun descriptor(entry: JsonObject, club: Boolean = false): DbFile {
            val name = entry.field("path").asString
            check(paths.add(name)) { "중복 파일: $name" }
            val prefix = if (club) "" else "file_"
            val crc = entry.field(prefix + "crc32")
            val v = entry.field("version").asString.toIntOrNull() ?: error("$name 버전 오류")
            check(v in 1..999999) { "$name 버전 오류" }
            return DbFile(name, v, entry.field(prefix + "size").asLong,
                if (club) crc.asString.toLong(16) else crc.asLong,
                entry.field(prefix + "sha256").asString.lowercase())
        }
        for ((key, slot) in mapOf("catalog" to 1, "boundary" to 2, "release" to 7, "watch_release" to 6)) {
            if (slot == 6 && !parts.has(key)) continue
            val file = descriptor(parts.field(key).asJsonObject)
            val expected = when (key) {
                "boundary" -> {
                    val origin = file.path.split('/').getOrNull(1)?.toIntOrNull()
                    check(origin != null && origin in file.version..version) { "경계 파일 릴리즈 오류" }
                    "releases/${origin.six()}/nation_boundary_${file.version.six()}.dat"
                }
                "watch_release" -> folder + "watch/release_$id.dat"
                else -> {
                    val expectedPath = folder + "${key}_$id.dat"
                    check(latest.field(key + "_path").asString == expectedPath) { "$key 파일명 불일치" }
                    expectedPath
                }
            }
            check(file.path == expected && (slot == 2 || file.path.startsWith(folder) && file.version == version)) {
                "$key 경로 또는 버전 불일치"
            }
            components[slot] = file
        }
        listOf("KOR", "SEA", "JPN").forEachIndexed { i, region ->
            val file = descriptor(regions.field(region).asJsonObject)
            check(file.path == "ndb/${region}_${file.version.six()}.ndb") { "$region 경로 불일치" }
            components[i + 3] = file
        }
        val courses = mutableListOf<CourseUpdate>()
        val ids = HashSet<Long>()
        for (item in files) {
            val entry = item.asJsonObject
            check(ids.add(entry.field("gc_id").asLong)) { "골프장 ID 중복" }
            gdb[entry.field("gc_id").asLong] = descriptor(entry, true)
            val region = entry.field("region").asString
            val country = entry.get("country")?.takeIf { it.isJsonPrimitive }?.asString
                ?.takeIf { it.isNotBlank() } ?: when (region) {
                    "KOR" -> "대한민국"
                    "JPN" -> "일본"
                    "SEA" -> "동남아"
                    else -> region
                }
            val versionNumber = entry.field("version").asInt
            check(versionNumber > 0) { "골프장 버전 오류" }
            courses += CourseUpdate(entry.field("gc_id").asLong, country, entry.field("gc_name").asString,
                versionNumber, entry.field("path").asString, entry.field("size").asLong, entry.field("sha256").asString)
        }
        return ServerInfo(PhoneDb(version, courses, components.size), components, gdb, latest)
    }
}

internal data class ServerInfo(val db: PhoneDb, val parts: Map<Int, DbFile>,
                               val gdb: Map<Long, DbFile>, val latest: JsonObject)
