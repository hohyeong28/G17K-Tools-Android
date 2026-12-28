package com.mw.update4g17k

internal data class WatchCity(val id: Int, val name: String, val offset: Int, val local: Boolean = false)
internal data class SosSetting(val number: String, val enabled: Boolean) {
    override fun toString() = "SOS(enabled=$enabled)"
}

internal fun normalizeWatchPhone(raw: String, maxLength: Int): String {
    val number = raw.filterNot { it.isWhitespace() || it in "-()." }
    require(number.matches(Regex("\\+?[0-9]{3,}"))) {
        "숫자로 전화번호를 입력하세요. 국제번호는 +로 시작할 수 있습니다."
    }
    require(number.length <= maxLength) { "전화번호는 국가번호를 포함해 최대 " + maxLength + "자입니다." }
    return number
}

internal interface WatchSettingsIo {
    fun readSos(): SosSetting
    fun updateSos(setting: SosSetting)
    fun readCities(): List<WatchCity>
    fun createCity(city: WatchCity)
    fun updateCity(city: WatchCity)
    fun deleteCity(id: Int)
    fun replaceContacts(bytes: ByteArray)
}

internal fun WatchSettingsIo.saveSos(previous: SosSetting, desired: SosSetting) {
    require(!desired.enabled || desired.number.isNotEmpty()) { "긴급 연락처를 먼저 등록하세요." }
    // The watch UI terminates the 18-byte number field at byte 17.
    if (desired.number.isNotEmpty()) require(normalizeWatchPhone(desired.number, 17) == desired.number)
    check(readSos() == previous) { "워치의 SOS 설정이 변경됐습니다. 다시 열어 확인하세요." }
    if (previous == desired) return
    updateSos(desired)
    check(readSos() == desired) { "워치의 SOS 설정이 일치하지 않습니다. 다시 확인하세요." }
}

internal enum class SettingTopic { SOS, CITIES, CONTACTS }
internal sealed class SettingEvent(val topic: SettingTopic) {
    class Sos(val value: SosSetting) : SettingEvent(SettingTopic.SOS)
    class Cities(val items: List<WatchCity>) : SettingEvent(SettingTopic.CITIES)
    class Contacts(val total: Int, val done: Int, val deletion: Boolean = false) : SettingEvent(SettingTopic.CONTACTS)
    class Error(topic: SettingTopic, val message: String) : SettingEvent(topic)
}

/** Exactly one settings transaction owns the existing WatchFiles session.
 * Registration precedes enqueue so even inline SDK replies cannot be lost. */
internal class SettingsReplies(private val timeout: Long = 10_000) {
    private class Pending(val topic: SettingTopic) {
        val events = java.util.concurrent.LinkedBlockingQueue<SettingEvent>()
    }
    @Volatile private var pending: Pending? = null
    @Volatile private var connected = true
    @Volatile private var expired = false

    fun offer(event: SettingEvent) {
        pending?.takeIf { it.topic == event.topic }?.events?.offer(event)
    }

    fun timeout(topic: SettingTopic) {
        if (pending?.topic != topic) return
        expired = true
        offer(SettingEvent.Error(topic, "설정 응답 시간 초과. 워치를 다시 연결하세요."))
    }

    fun disconnect() {
        connected = false
        pending?.let { it.events.offer(SettingEvent.Error(it.topic, "워치 연결이 변경되었습니다.")) }
    }

    fun checkReady() {
        check(connected) { "워치 연결이 변경되었습니다." }
        check(!expired) { "이전 설정 응답이 지연됐습니다. 워치를 다시 연결하세요." }
    }

    fun exchange(topic: SettingTopic, deleting: Boolean = false, send: () -> Boolean): SettingEvent {
        val slot = Pending(topic)
        synchronized(this) {
            check(pending == null) { "설정 전송 중입니다." }
            pending = slot
        }
        try {
            checkReady()
            check(send()) { "워치로 요청을 보내지 못했습니다. 다시 시도하세요." }
            var size = 0
            var done = 0
            while (true) {
                val event = slot.events.poll(timeout, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (event == null) {
                    expired = true
                    error("설정 응답 시간 초과. 워치를 다시 연결한 후 확인하세요.")
                }
                checkReady()
                if (event is SettingEvent.Error) error(event.message)
                if (event is SettingEvent.Contacts) {
                    if (event.deletion != deleting) continue
                    if (deleting) return event
                    if (size == 0) size = event.total
                    check(size > 0 && size == event.total && event.done in done..size) {
                        "연락처 전송 상태를 확인하지 못했습니다. 목록을 다시 전송하세요."
                    }
                    done = event.done
                    if (done < size) continue
                }
                return event
            }
        } catch (e: InterruptedException) {
            expired = true
            throw e
        } finally {
            pending = null
        }
    }
}
