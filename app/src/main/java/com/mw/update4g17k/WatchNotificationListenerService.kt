package com.mw.update4g17k

import android.app.Notification
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri

class WatchNotificationListenerService : NotificationListenerService() {
    private val main = Handler(Looper.getMainLooper())
    private val worker = HandlerThread("g17k-alerts")
    private lateinit var background: Handler
    private val reader by lazy { WatchAlertReader(applicationContext) }

    override fun onCreate() {
        super.onCreate()
        worker.start()
        background = Handler(worker.looper)
    }

    override fun onDestroy() {
        worker.quit()
        super.onDestroy()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        main.post { WatchNotificationRelay.current?.refresh() }
    }

    override fun onListenerDisconnected() {
        main.post { WatchNotificationRelay.current?.listenerDisconnected() }
        if (Build.VERSION.SDK_INT >= 24 && NotificationSettingsStore.access(this)) {
            runCatching { requestRebind(ComponentName(this, javaClass)) }
        }
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val received = SystemClock.elapsedRealtime()
        main.post {
            val relay = WatchNotificationRelay.current ?: return@post
            val token = relay.subscription ?: return@post
            // Serialize contact queries and removals, including on Android 6 binder threads.
            background.post extractEvent@{
                if (SystemClock.elapsedRealtime() - received > 30_000) return@extractEvent
                val item = runCatching { reader.extract(sbn, token.settings, received) }.getOrNull()
                main.post {
                    if (relay.subscription === token) {
                        if (item == null) relay.remove(sbn.key) else relay.post(token, item)
                    }
                }
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        val key = sbn.key
        main.post {
            val relay = WatchNotificationRelay.current ?: return@post
            val token = relay.subscription ?: return@post
            background.post {
                main.post { if (relay.subscription === token) relay.remove(key) }
            }
        }
    }

}

internal class WatchAlertReader(private val context: Context) {
    private val whitespace = Regex("""[\s\u0000]+""")
    private fun clean(value: CharSequence?) =
        value?.toString()?.replace(whitespace, " ")?.trim().orEmpty()

    // Some dialers supply CallStyle without CATEGORY_CALL. Its extras are present
    // from Android 12, although their inline constants were made public in API 34.
    @SuppressLint("InlinedApi")
    private fun callType(n: Notification) =
        if (Build.VERSION.SDK_INT >= 31) n.extras.getInt(Notification.EXTRA_CALL_TYPE) else 0

    @SuppressLint("InlinedApi")
    private fun incoming(n: Notification, type: Int): Boolean {
        if (type != 0) return type == Notification.CallStyle.CALL_TYPE_INCOMING
        val actions = n.actions.orEmpty().map { clean(it.title).lowercase() }
        val answer = actions.any { it in setOf("answer", "accept", "받기", "응답", "전화 받기", "接听", "接聽", "応答") }
        val decline = actions.any { it in setOf("decline", "reject", "거절", "거부", "拒绝", "拒接", "拒否") }
        return (answer && decline) || (n.fullScreenIntent != null && actions.size != 1)
    }

    private fun tel(uri: String?): String = uri?.takeIf { it.startsWith("tel:") }
        ?.let { it.toUri().schemeSpecificPart }.orEmpty()

    // Prefer an explicit tel: address over free-form notification text. Never
    // choose one person arbitrarily from a multi-party notification.
    @Suppress("DEPRECATION")
    private fun peoplePhone(n: Notification): String {
        val people = if (Build.VERSION.SDK_INT >= 28)
            n.extras.getParcelableArrayList<android.app.Person>(Notification.EXTRA_PEOPLE_LIST)
                .orEmpty().map { it.uri } else emptyList()
        val legacy = n.extras.getStringArray(Notification.EXTRA_PEOPLE).orEmpty()
        return (people + legacy).mapNotNull { CallerIdResolver.normalize(tel(it)) }
            .distinct().singleOrNull().orEmpty()
    }

    fun extract(sbn: StatusBarNotification, settings: AlertSettings, received: Long): WatchAlert? {
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        val pkg = sbn.packageName
        val posted = sbn.postTime.takeIf { it > 0 } ?: System.currentTimeMillis()
        val age = (System.currentTimeMillis() - posted).coerceAtLeast(0)
        if (age > 30_000) return null
        val extras = n.extras
        val type = callType(n)
        if (n.category == Notification.CATEGORY_CALL || type != 0) {
            if (!settings.calls || (pkg !in NotificationSettingsStore.phonePackages &&
                    pkg != NotificationSettingsStore.dialer(context)) || !incoming(n, type)) return null
            var name = ""
            var phone = ""
            if (Build.VERSION.SDK_INT >= 31) {
                @Suppress("DEPRECATION")
                val person = extras.getParcelable<android.app.Person>(Notification.EXTRA_CALL_PERSON)
                name = clean(person?.name)
                phone = tel(person?.uri)
            }
            if (name.isEmpty()) name = clean(extras.getCharSequence(Notification.EXTRA_TITLE))
            if (CallerIdResolver.normalize(phone) == null) {
                phone = CallerIdResolver.normalize(name) ?: runCatching { peoplePhone(n) }.getOrNull()
                    ?.takeIf { it.isNotEmpty() } ?: clean(extras.getCharSequence(Notification.EXTRA_TEXT))
            }
            val caller = CallerIdResolver.incoming(name, phone,
                { CallerIdResolver.lookup(context, it) }, { CallerIdResolver.uniquePhone(context, it) })
            return WatchAlert(sbn.key, WatchApps.PHONE, clean(caller.title), "전화 수신",
                posted, received + 15_000 - age, phone = caller.phone)
        }

        if (!settings.messages || sbn.isOngoing || n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0 ||
            pkg in NotificationSettingsStore.phonePackages || n.category == "missed_call") return null
        val id = settings.messageId(pkg, NotificationSettingsStore.smsPackage(context)) ?: return null
        val sms = id == WatchApps.SMS
        if (!sms && pkg == NotificationSettingsStore.dialer(context)) return null
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        val last = style?.messages?.lastOrNull()
        // MessagingStyle uses a null sender for the user's own inline replies.
        if (last != null && last.person == null) return null
        val sender = clean(last?.person?.name).ifEmpty { clean(extras.getCharSequence(Notification.EXTRA_TITLE)) }
        val body = clean(last?.text)
            .ifEmpty { clean(extras.getCharSequence(Notification.EXTRA_BIG_TEXT)) }
            .ifEmpty { clean(extras.getCharSequence(Notification.EXTRA_TEXT)) }
            .ifEmpty { clean(extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.lastOrNull()) }
        if (sender.isEmpty() && body.isEmpty()) return null
        val title = when {
            sms -> CallerIdResolver.display(sender, tel(last?.person?.uri), "발신자 정보 없음") {
                CallerIdResolver.lookup(context, it)
            }
            id == WatchApps.OTHER -> listOf(label(pkg), sender).filter { it.isNotBlank() }.joinToString(" · ")
            else -> sender.ifEmpty { label(pkg) }
        }
        return WatchAlert(sbn.key, id, title, body, posted, received + 30_000 - age)
    }

    @Suppress("DEPRECATION")
    private fun label(pkg: String) = runCatching {
        val pm = context.packageManager
        clean(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)))
    }.getOrDefault("메시지")
}
