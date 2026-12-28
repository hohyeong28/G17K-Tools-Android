package com.mw.update4g17k

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.szabh.smable3.BleKey
import com.szabh.smable3.BleKeyFlag
import com.szabh.smable3.component.BleConnector
import com.szabh.smable3.entity.BleSOSSettings
import com.szabh.smable3.entity.BleWorldClock
import kotlin.concurrent.thread

/** A fresh instance per BLE session. Never transfer a draft to the next watch. */
internal class SettingsBridge(private val address: String, private val valid: () -> Boolean) : WatchSettingsIo {
    private val link = BleConnector.mBluetoothGatt
    private val replies = SettingsReplies()
    private var legacySos = false
    private val main = Handler(Looper.getMainLooper())

    companion object {
        @Volatile private var current: SettingsBridge? = null
        @Synchronized fun attach(address: String, valid: () -> Boolean): SettingsBridge {
            detach()
            return SettingsBridge(address, valid).also { current = it }
        }
        @Synchronized fun detach() {
            current?.replies?.disconnect()
            current = null
        }
        fun forWatch(address: String) = current?.takeIf { it.address.equals(address, true) && it.ready() }
    }

    private fun ready() = current === this && link != null && link === BleConnector.mBluetoothGatt && valid()
    private fun guard() {
        check(ready()) { "워치 연결이 변경됐습니다. 설정을 다시 열어주세요." }
        replies.checkReady()
    }

    // Reuse the same owner as DB/music/OTA/watch faces. The file owner also defers
    // AGPS streams and the notification/weather queues while the exchange is active.
    fun <T> execute(interactive: Boolean, work: (WatchSettingsIo) -> T): T {
        guard()
        check(FirmwareOta.state?.running != true && FaceTransfer.state?.running != true &&
            MusicTransfer.state?.running != true) { "기존 전송이 완료된 후 다시 시도하세요." }
        val result = UpdaterBleService.withWatch { actual, _ ->
            check(actual.equals(address, true)) { "워치 연결이 변경되었습니다." }
            guard()
            work(this)
        }
        if (interactive) main.post { if (ready()) refreshSchedule?.invoke() }
        return result
    }

    var refreshSchedule: (() -> Unit)? = null
    var sosUpdate: ((SosSetting) -> Unit)? = null
    var cityDeleted: ((Int) -> Unit)? = null

    private fun topic(key: BleKey) = when (key) {
        BleKey.SOS_SET -> SettingTopic.SOS
        BleKey.APP_FILE -> SettingTopic.SOS_NAME
        BleKey.WORLD_CLOCK -> SettingTopic.CITIES
        BleKey.CONTACT -> SettingTopic.CONTACTS
        else -> null
    }

    fun timedOut(key: BleKey) {
        val type = topic(key) ?: return
        replies.timeout(type)
    }

    fun command(key: BleKey, flag: BleKeyFlag, ok: Boolean) {
        val type = topic(key) ?: return
        if (!ok) replies.offer(SettingEvent.Error(type, "워치 설정 전송에 실패했습니다. 연결과 저장 상태를 확인하세요."))
        else if (key == BleKey.CONTACT && flag == BleKeyFlag.DELETE) {
            replies.offer(SettingEvent.Contacts(0, 0, true))
        }
    }

    fun contacts(ok: Boolean, total: Int, done: Int) {
        replies.offer(if (ok) SettingEvent.Contacts(total, done) else
            SettingEvent.Error(SettingTopic.CONTACTS, "연락처 전송 중단. 다시 연결한 후 목록을 재전송하세요."))
    }

    fun sos(value: BleSOSSettings, unsolicited: Boolean) {
        val record = SosSetting(value.mPhone.trimEnd('\u0000'), value.mEnabled != 0)
        if (!unsolicited) replies.offer(SettingEvent.Sos(record))
        else main.post { if (ready()) sosUpdate?.invoke(record) }
    }

    fun cities(items: List<BleWorldClock>) {
        replies.offer(SettingEvent.Cities(items.map {
            WatchCity(it.mId, it.mCityName.trimEnd('\u0000'), it.mTimeZoneOffset, it.isLocal != 0)
        }))
    }

    fun removed(id: Int) = main.post { if (ready()) cityDeleted?.invoke(id) }

    fun sosNameProgress(ok: Boolean, code: Int, total: Int, done: Int) {
        replies.offer(SettingEvent.NameAck(ok, code, total, done))
    }

    fun sosNameData(type: Int, size: Int, index: Int, data: ByteArray) {
        if (type == SosNameRequest.TYPE && index == 0 && size == data.size && size in 11..61) {
            replies.offer(SettingEvent.NameData(data.copyOf()))
        }
    }

    private fun readNumber(): SosSetting {
        val response = replies.exchange(SettingTopic.SOS) {
            guard()
            BleConnector.sendData(BleKey.SOS_SET, BleKeyFlag.READ)
        }
        return (response as SettingEvent.Sos).value
    }

    private fun exchangeName(setting: SosSetting, write: Boolean): SosSetting {
        val request = SosNameRequest(setting, write)
        val result = replies.exchange(SettingTopic.SOS_NAME, nameRequest = request) {
            guard()
            BleConnector.sendData(BleKey.APP_FILE, BleKeyFlag.UPDATE, request.packet)
        }
        return (result as SettingEvent.Sos).value
    }

    override fun readSos(): SosSetting {
        val standard = readNumber()
        if (legacySos) return standard
        val contact = exchangeName(standard, write = false)
        // Only an explicit NOT_SUPPORT reply enables number-only mode for this connection.
        legacySos = contact.name == null
        return contact
    }

    override fun updateSos(setting: SosSetting) {
        guard()
        val payload = BleSOSSettings(if (setting.enabled) 1 else 0, setting.number).toByteArray()
        check(payload.size == 20 && BleConnector.sendData(BleKey.SOS_SET, BleKeyFlag.UPDATE, payload)) {
            "긴급 연락처 저장 요청에 실패했습니다."
        }
        if (setting.name != null && setting.number.isNotEmpty()) {
            // The name cannot set the dial target. Confirm the standard write first.
            check(readNumber() == setting.copy(name = null)) {
                "워치에서 전화번호 변경을 확인하지 못했습니다. SOS 설정을 다시 열어주세요."
            }
            exchangeName(setting, write = true)
        }
    }

    override fun readCities(): List<WatchCity> {
        val response = replies.exchange(SettingTopic.CITIES) {
            guard()
            // 0x7f asks the firmware for all slots, including a valid empty list.
            BleConnector.sendInt8(BleKey.WORLD_CLOCK, BleKeyFlag.READ, 0x7f)
        }
        val cities = (response as SettingEvent.Cities).items
        check(cities.size <= 5 && cities.all { it.id in 0..4 } && cities.distinctBy { it.id }.size == cities.size) {
            "워치의 도시 목록을 확인할 수 없습니다."
        }
        return cities
    }

    // The SDK only reports generic success for certain flags, not every CREATE/DELETE.
    // Queue a READ behind the write and use the watch's own values for confirmation.
    private fun writeCity(city: WatchCity, flag: BleKeyFlag) {
        guard()
        require(city.id in 0..4 && city.offset in -48..56 && city.name.isNotBlank() && city.name.length <= 31)
        val payload = BleWorldClock(if (city.local) 1 else 0, city.offset, 0, city.name)
            .apply { mId = city.id }.toByteArray()
        check(payload.size == 68 && BleConnector.sendData(BleKey.WORLD_CLOCK, flag, payload)) {
            "도시 저장 요청에 실패했습니다."
        }
        check(readCities().any {
            (flag == BleKeyFlag.CREATE || it.id == city.id) && it.name == city.name &&
                it.offset == city.offset && it.local == city.local
        }) { "워치에서 도시 저장을 확인하지 못했습니다. 다시 열어 확인하세요." }
    }

    override fun createCity(city: WatchCity) = writeCity(city, BleKeyFlag.CREATE)
    override fun updateCity(city: WatchCity) = writeCity(city, BleKeyFlag.UPDATE)
    override fun deleteCity(id: Int) {
        guard()
        require(id in 0..4)
        check(BleConnector.sendInt8(BleKey.WORLD_CLOCK, BleKeyFlag.DELETE, id)) { "도시 삭제 요청에 실패했습니다." }
        check(readCities().none { it.id == id }) { "워치에서 도시 삭제를 확인하지 못했습니다." }
    }

    override fun replaceContacts(bytes: ByteArray) {
        require(bytes.size % 40 == 0 && bytes.size <= 50 * 40) { "연락처는 최대 50개까지 전송할 수 있습니다." }
        replies.exchange(SettingTopic.CONTACTS, deleting = bytes.isEmpty()) {
            guard()
            if (bytes.isEmpty()) BleConnector.sendInt8(BleKey.CONTACT, BleKeyFlag.DELETE, 0)
            else BleConnector.sendStream(BleKey.CONTACT, bytes)
        }
    }
}

/** No permanent poll. Schedule only while connected and a managed zone needs checking. */
internal class ClockSchedule(private val context: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private var owner: SettingsBridge? = null
    private var registered = false
    private var generation = 0
    private var pending: Runnable? = null
    private val changes = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { owner?.refreshSchedule?.invoke() }
    }

    fun connect(bridge: SettingsBridge, address: String) {
        disconnect()
        owner = bridge
        val filter = IntentFilter(Intent.ACTION_TIMEZONE_CHANGED).apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
        }
        registered = runCatching {
            ContextCompat.registerReceiver(context, changes, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess
        bridge.refreshSchedule = { schedule(bridge, address, 5000L, 0) }
        bridge.refreshSchedule?.invoke()
    }

    private fun schedule(bridge: SettingsBridge, address: String, delay: Long, retries: Int) {
        if (owner !== bridge) return
        val token = ++generation
        pending?.let { handler.removeCallbacks(it) }
        val task = Runnable {
            thread(name = "watch-city-sync") {
                val next = runCatching {
                    bridge.execute(false) { WorldClockSync.refresh(context, address, it) }
                }.getOrNull()
                handler.post {
                    if (generation == token && owner === bridge) {
                        if (next == null && retries < 3) schedule(bridge, address, 60_000L, retries + 1)
                        else if (next == null) schedule(bridge, address, 3_600_000L, 0)
                        else if (next > 0) schedule(bridge, address, maxOf(next, 1000L), 0)
                    }
                }
            }
        }
        pending = task
        handler.postDelayed(task, delay)
    }

    fun disconnect() {
        generation++
        pending?.let { handler.removeCallbacks(it) }
        pending = null
        owner?.refreshSchedule = null
        owner = null
        if (registered) runCatching { context.unregisterReceiver(changes) }
        registered = false
    }
}
