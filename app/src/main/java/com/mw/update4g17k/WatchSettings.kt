package com.mw.update4g17k

internal data class WatchCity(val id: Int, val name: String, val offset: Int, val local: Boolean = false)
// null = legacy number-only protocol. Empty = the watch supports names but none is set.
internal data class SosSetting(val number: String, val enabled: Boolean, val name: String? = null) {
    override fun toString() = "SOS(enabled=$enabled)"
}

internal fun normalizeSosName(raw: String): String {
    val name = raw.trim()
    require(name.none { it.isISOControl() || it == '\u2028' || it == '\u2029' }) {
        "이름에 줄바꿈이나 제어 문자를 사용할 수 없습니다."
    }
    val bytes = runCatching { name.encodeToByteArray(throwOnInvalidSequence = true) }.getOrNull()
    require(bytes != null && bytes.size <= 32) {
        "연락처 이름은 32바이트 이내로 입력하세요. 한글은 최대 10자입니다."
    }
    return name
}

internal fun compactWatchPhone(raw: String) = raw.filterNot { it.isWhitespace() || it in "-()." }

internal fun normalizeWatchPhone(raw: String, maxLength: Int): String {
    val number = compactWatchPhone(raw)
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

internal fun WatchSettingsIo.saveSos(
    previous: SosSetting, desired: SosSetting, onWriteStarted: () -> Unit = {}
) {
    require(!desired.enabled || desired.number.isNotEmpty()) { "긴급 연락처를 먼저 등록하세요." }
    require((previous.name == null) == (desired.name == null)) {
        "워치의 이름 저장 기능을 다시 확인하세요."
    }
    desired.name?.let { name ->
        require(normalizeSosName(name) == name && (name.isEmpty() || desired.number.isNotEmpty())) {
            "이름과 긴급 전화번호를 확인하세요."
        }
    }
    // The legacy SOS record supports up to 17 phone characters.
    if (desired.number.isNotEmpty()) require(normalizeWatchPhone(desired.number, 17) == desired.number)
    val current = readSos()
    if (current != previous) throw SosSaveFailure(current, attempted = false)
    if (previous == desired) return

    // SOS_SET can already have changed the actual dial target when the name
    // transfer fails. Never resend a write here, never report the preflight read.
    onWriteStarted()
    val actual = try {
        updateSos(desired)
        readSos()
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw SosSaveFailure(null, attempted = true, cause = e)
    } catch (e: Exception) {
        // The same session guard rejects disconnected or expired transactions.
        // A lost acknowledgement can still be resolved by a complete fresh read.
        try {
            readSos()
        } catch (readError: Exception) {
            if (readError is InterruptedException) Thread.currentThread().interrupt()
            throw SosSaveFailure(null, attempted = true, cause = e)
        }
    }
    if (actual != desired) throw SosSaveFailure(actual, attempted = true)
}

internal class SosSaveFailure(
    val actual: SosSetting?, val attempted: Boolean, cause: Exception? = null
) : IllegalStateException("워치의 SOS 설정을 확인하세요.", cause)

internal enum class SettingTopic { SOS, SOS_NAME, CITIES, CONTACTS }
internal sealed class SettingEvent(val topic: SettingTopic) {
    class Sos(val value: SosSetting) : SettingEvent(SettingTopic.SOS)
    class NameData(val data: ByteArray) : SettingEvent(SettingTopic.SOS_NAME)
    class NameAck(val ok: Boolean, val code: Int, val total: Int, val done: Int) : SettingEvent(SettingTopic.SOS_NAME)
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

    fun exchange(topic: SettingTopic, deleting: Boolean = false, nameRequest: SosNameRequest? = null,
                 send: () -> Boolean): SettingEvent {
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
                if (nameRequest != null) {
                    val reply = nameRequest.accept(event) ?: continue
                    return reply
                }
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
