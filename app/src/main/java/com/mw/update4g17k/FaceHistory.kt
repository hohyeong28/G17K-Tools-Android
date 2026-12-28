package com.mw.update4g17k

import java.io.File
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest

internal data class SavedFace(val key: String, val time: Long, val id: Int, val style: FaceStyle,
                              val preview: ByteArray, val photo: ByteArray?)

internal data class FaceEntry(val key: String, val time: Long, val id: Int, val ids: Set<Int>)

internal class FaceSlots(allIds: List<Int>) {
    companion object {
        const val EMBEDDED = 6
        const val LIMIT = 6
    }
    // G17K returns the six embedded .ef entries first, followed by downloaded .wf entries.
    init { require(allIds.size in EMBEDDED..(EMBEDDED + LIMIT)) { "워치 페이스 목록을 확인할 수 없습니다." } }
    private val downloaded = allIds.drop(EMBEDDED)
    val count get() = downloaded.size
    fun contains(entry: FaceEntry) = downloaded.any { it in entry.ids }
}

// One atomically replaced file per design. Exclude timestamp, watch ID and preview
// (which contains the current clock) from the identity of a design.
internal class FaceHistory(
    private val dir: File,
    private val replaceFile: (File, File) -> Boolean = ::replacePrivateFile
) {
    private val pattern = Regex("[0-9a-f]{64}")
    private fun file(key: String): File {
        require(pattern.matches(key))
        return File(dir, "$key.face")
    }

    private fun DataInputStream.block(limit: Int): ByteArray {
        val n = readInt()
        require(n in 0..limit)
        return ByteArray(n).also { readFully(it) }
    }

    private fun DataInputStream.header(key: String): FaceEntry {
        val version = readInt()
        require(version == 1 || version == 2)
        val time = readLong()
        val id = readInt()
        val ids = mutableSetOf(id)
        if (version == 2) {
            val n = readInt()
            require(n in 0..(available() / 4))
            repeat(n) { ids.add(readInt()) }
        }
        return FaceEntry(key, time, id, ids)
    }

    fun read(key: String, full: Boolean = true): SavedFace =
        DataInputStream(file(key).inputStream().buffered()).use { input ->
            val entry = input.header(key)
            val style = FaceStyle(input.readInt(), input.readInt(), input.readBoolean())
            require(style.position in 0..2 && style.colorIndex in FaceStyle.colors.indices)
            val preview = input.block(300000)
            val photo = if (full) input.block(1200000).takeIf { it.isNotEmpty() } else null
            if (full) require(key == identity(style, photo))
            SavedFace(key, entry.time, entry.id, style, preview, photo)
        }

    fun list(): List<FaceEntry> = dir.listFiles().orEmpty()
        .filter { it.extension == "face" && pattern.matches(it.nameWithoutExtension) }
        .mapNotNull { f ->
            runCatching {
                DataInputStream(f.inputStream().buffered(128)).use { it.header(f.nameWithoutExtension) }
            }.getOrNull()
        }.sortedByDescending { it.time }

    fun nextId(now: Long): Int = maxOf((now / 1000L).toInt(), (list().maxOfOrNull { it.id } ?: 0) + 1)

    private fun identity(style: FaceStyle, photo: ByteArray?): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(byteArrayOf(style.position.toByte(), style.colorIndex.toByte(), if (style.steps) 1 else 0))
        photo?.let { digest.update(it) }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun save(id: Int, style: FaceStyle, photo: ByteArray?, preview: ByteArray, now: Long) {
        require(preview.size in 1..300000 && (photo == null || photo.size in 1..1200000))
        val key = identity(style, photo)
        check(dir.isDirectory || dir.mkdirs())
        val existing = list()
        val tmp = File.createTempFile("new", ".tmp", dir)
        try {
            DataOutputStream(tmp.outputStream().buffered()).use {
                it.writeInt(2)
                it.writeLong(maxOf(now, (existing.firstOrNull()?.time ?: 0L) + 1))
                it.writeInt(id)
                // A resend receives a new ID. The previous copy may still exist on a watch.
                val earlier = existing.firstOrNull { it.key == key }?.ids.orEmpty() - id
                it.writeInt(earlier.size)
                earlier.forEach { old -> it.writeInt(old) }
                it.writeInt(style.position)
                it.writeInt(style.colorIndex)
                it.writeBoolean(style.steps)
                it.writeInt(preview.size)
                it.write(preview)
                it.writeInt(photo?.size ?: 0)
                if (photo != null) it.write(photo)
            }
            val dest = file(key)
            check(replaceFile(tmp, dest))
        } finally {
            tmp.delete()
        }
    }

    fun delete(key: String) { check(file(key).delete()) }
}
