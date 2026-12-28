package com.mw.update4g17k

import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

/**
 * One APP_FILE packet, no filesystem operation. The SDK returns stream progress
 * and, for a supported read, a separate THIRD_PARTY_DATA update in either order.
 * See g17k_sos_name.c. A missing reply is never an empty name.
 */
internal class SosNameRequest(private val contact: SosSetting, private val write: Boolean) {
    companion object {
        const val TYPE = 0x53
        private const val NOT_SUPPORTED = 1
        private const val HEADER = 9
        private val sequence = AtomicInteger(kotlin.random.Random.nextInt())
    }

    val packet: ByteArray
    private var acknowledged = false
    private var readback: String? = null

    init {
        val phone = contact.number.encodeToByteArray()
        check(phone.size <= 18) { "워치의 긴급 전화번호 길이를 확인하세요." }
        val name = if (write) normalizeSosName(checkNotNull(contact.name)).encodeToByteArray() else byteArrayOf()
        require(name.isEmpty() || phone.isNotEmpty())
        val size = 11 + phone.size + name.size
        // Big-endian stream header followed by the versioned label request.
        packet = ByteBuffer.allocate(HEADER + size)
            .put(TYPE.toByte()).putInt(size).putInt(0)
            .put("GSN1".encodeToByteArray()).put(if (write) 2 else 1)
            .putInt(sequence.incrementAndGet())
            .put(if (contact.enabled) 1 else 0).put(phone.size.toByte()).put(phone).put(name).array()
    }

    fun accept(event: SettingEvent): SettingEvent.Sos? {
        val size = packet.size - HEADER
        when (event) {
            is SettingEvent.NameAck -> {
                check(event.total == size && event.done == size) { "긴급 연락처 전송 길이를 확인할 수 없습니다." }
                if (!write && !event.ok && event.code == NOT_SUPPORTED && readback == null) {
                    return SettingEvent.Sos(contact.copy(name = null))
                }
                check(event.ok && event.code == 0) {
                    if (write) "번호가 저장되었으나 이름 저장을 확인하지 못했습니다. SOS 설정을 다시 열어주세요."
                    else "워치의 SOS 설정을 다시 열어 확인하세요."
                }
                if (write) return SettingEvent.Sos(contact)
                acknowledged = true
            }
            is SettingEvent.NameData -> {
                val bytes = event.data
                // A delayed reply from a previous request must not label this number.
                if (write || bytes.size < size || (0 until size).any { packet[HEADER + it] != bytes[it] }) return null
                val name = runCatching { bytes.decodeToString(size, bytes.size, throwOnInvalidSequence = true) }
                    .getOrNull()
                check(name != null && (name.isEmpty() || contact.number.isNotEmpty()) &&
                    normalizeSosName(name) == name) { "워치의 연락처 이름을 확인할 수 없습니다." }
                readback = name
            }
            else -> error("긴급 연락처 응답을 확인할 수 없습니다.")
        }
        if (!acknowledged || readback == null) return null
        return SettingEvent.Sos(contact.copy(name = readback))
    }
}
