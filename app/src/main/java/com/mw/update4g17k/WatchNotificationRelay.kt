package com.mw.update4g17k

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.szabh.smable3.BleKey
import com.szabh.smable3.BleKeyFlag
import com.szabh.smable3.component.BleConnector
import com.szabh.smable3.entity.BleNotification
import com.szabh.smable3.entity.BleNotificationSettings2
import com.szabh.smable3.entity.BleNotification2
import java.lang.ref.WeakReference

/** Only UpdaterBleService owns the BLE connection. Never start it for an alert. */
internal class WatchNotificationRelay(
    private val context: Context,
    private val files: WatchFiles,
    private val ready: () -> Boolean
) {
    companion object {
        private var active: WeakReference<WatchNotificationRelay>? = null
        val current get() = active?.get()
    }

    private val main = Handler(Looper.getMainLooper())
    private var queue = AlertOutbox()
    private var mask: Long? = null
    private var nextWrite = 0L
    private var drainPending = false
    private val drain = Runnable {
        drainPending = false
        sendNext()
    }

    // A fresh reference invalidates in-flight contact lookups after any session or policy change.
    class Subscription(val settings: AlertSettings)
    var subscription: Subscription? = null
        private set

    fun connect() {
        disconnect()
        if (!ready()) return
        active = WeakReference(this)
        nextWrite = SystemClock.elapsedRealtime() + 450
        refresh()
    }

    fun disconnect() {
        if (current === this) active = null
        main.removeCallbacks(drain)
        drainPending = false
        subscription = null
        mask = null
        queue = AlertOutbox()
    }

    fun refresh() {
        if (current !== this) return
        val settings = NotificationSettingsStore.read(context) ?: return
        val access = NotificationSettingsStore.access(context)
        val effective = settings.takeIf { access && (it.calls || it.messages) }
        if (subscription?.settings != effective) {
            queue.reset(SystemClock.elapsedRealtime())
            subscription = effective?.let { Subscription(it) }
        }
        mask = settings.mask(access)
        schedule()
    }

    fun post(token: Subscription, item: WatchAlert) {
        if (subscription !== token) return
        queue.post(item, SystemClock.elapsedRealtime())
        schedule()
    }

    fun remove(key: String) {
        queue.remove(key, SystemClock.elapsedRealtime())
        schedule()
    }

    fun listenerDisconnected() {
        subscription = null
        queue.reset(SystemClock.elapsedRealtime())
        refresh()
    }

    private fun schedule() {
        if (current !== this) return
        main.removeCallbacks(drain)
        drainPending = main.postDelayed(drain, (nextWrite - SystemClock.elapsedRealtime()).coerceAtLeast(0))
    }

    fun hasPriorityTraffic(): Boolean {
        val now = SystemClock.elapsedRealtime()
        return current === this && (mask != null || now < nextWrite || drainPending)
    }

    private fun sendNext() {
        if (current !== this || !ready()) return
        if (subscription != null && !NotificationSettingsStore.access(context)) {
            refresh()
            return
        }
        val item = queue.next(SystemClock.elapsedRealtime())
        val flags = mask
        if (flags == null && item == null) return
        val updateSettings = flags != null && item?.endCall != true
        val sent = runCatching {
            files.sendIfIdle {
                if (!ready() || FirmwareOta.state?.running == true || BleConnector.isSendStream()) false
                else if (updateSettings) {
                    val value = BleNotificationSettings2().apply { mNotificationBits = checkNotNull(flags) }
                    BleConnector.sendObject(BleKey.NOTIFICATION_REMINDER2, BleKeyFlag.UPDATE, value)
                } else sendAlert(checkNotNull(item))
            }
        }.getOrDefault(false)
        if (sent) {
            if (updateSettings) mask = null else queue.sent(checkNotNull(item))
        }
        nextWrite = SystemClock.elapsedRealtime() + if (sent) 250L else 500L
        schedule()
    }

    private fun sendAlert(item: WatchAlert): Boolean {
        val category = if (item.call) BleNotification.CATEGORY_INCOMING_CALL else BleNotification.CATEGORY_MESSAGE
        if (item.call && item.details && !item.endCall) {
            val caller = BleNotification2(mCategory = category, mTime = item.time,
                mPackage = item.app, mTitle = item.title.fitUtf8(31),
                mPhone = item.phone, mContent = item.body)
            return BleConnector.sendData(BleKey.NOTIFICATION2, BleKeyFlag.UPDATE, caller.toByteArray())
        }
        val data = BleNotification(mCategory = category,
            mTime = if (item.endCall) System.currentTimeMillis() else item.time,
            mPackage = item.app, mTitle = item.title.fitUtf8(if (item.call) 24 else 31),
            mContent = item.body.fitUtf8(250))
        val flag = if (item.endCall) BleKeyFlag.DELETE else BleKeyFlag.UPDATE
        // Serialize directly. Avoid the SDK's object cache/logging for personal content.
        return BleConnector.sendData(BleKey.NOTIFICATION, flag, data.toByteArray())
    }
}
