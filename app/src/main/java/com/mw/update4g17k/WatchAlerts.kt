package com.mw.update4g17k

// Indices in G17K's 64-bit NOTIFICATION_REMINDER2 mask. The watch compares
// package strings by prefix, so send only known IDs, never a truncated package.
internal object WatchApps {
    const val PHONE = "com.android.mobilephone"
    const val SMS = "com.android.mms"
    const val OTHER = "other"
    val messengers = listOf(
        "com.kakao.talk", "com.tencent.mm", "jp.naver.line.android", "com.whatsapp",
        "org.telegram.messenger", "com.facebook.orca", "com.instagram.android",
        "org.thoughtcrime.securesms", "com.nhn.android.band", "com.discord"
    )
    private val bits = mapOf(
        "com.android.email" to 3, "com.skype.raider" to 4, "com.facebook.katana" to 5,
        "com.whatsapp" to 6, "jp.naver.line.android" to 7, "com.instagram.android" to 8,
        "com.kakao.talk" to 9, "com.google.android.gm" to 10, "com.twitter.android" to 11,
        "com.linkedin.android" to 12, "com.sina.weibo" to 13, "com.tencent.mobileqq" to 14,
        "com.tencent.mm" to 15, "com.facebook.orca" to 16, "org.telegram.messenger" to 17,
        "kr.co.vcnc.android.couple" to 18, "com.nhn.android.navercafe" to 19,
        "com.google.android.youtube" to 20, "com.netflix.mediaclient" to 21,
        "com.snapchat.android" to 23, "com.google.android.apps.maps" to 27, "com.Slack" to 28,
        "com.discord" to 29, "com.tumblr" to 30, "com.pinterest" to 31, "com.zing.zalo" to 32,
        "com.imo.android.imoim" to 33, "com.vkontakte.android" to 34, "com.nhn.android.band" to 36,
        "org.thoughtcrime.securesms" to 39, "com.nate.nateon" to 40, "com.towneers.www" to 41,
        "com.kiwoom.heromts" to 42, "net.daum.android.cafe" to 43, "com.viber.voip" to 44,
        "com.sankuai.meituan" to 45, "com.alibaba.android.rimet" to 46
    )

    fun id(pkg: String) = if (pkg in bits) pkg else OTHER
    fun flag(pkg: String) = 1L shl (bits[pkg] ?: 0)
}

internal data class AlertSettings(
    val calls: Boolean = false,
    val messages: Boolean = false,
    val sms: Boolean = false,
    val apps: Set<String> = emptySet()
) {
    fun messageId(pkg: String, smsPackage: String?): String? = when {
        !messages -> null
        pkg == smsPackage -> if (sms) WatchApps.SMS else null
        pkg in apps -> WatchApps.id(pkg)
        else -> null
    }

    fun mask(access: Boolean): Long {
        if (!access) return 0L
        var value = 1L shl 62 // permitted. Bit 63 would mirror all messages.
        if (calls) value = value or 2L
        if (messages) {
            if (sms) value = value or 4L
            for (pkg in apps) value = value or WatchApps.flag(pkg)
        }
        return value
    }
}

internal fun String.fitUtf8(limit: Int): String {
    if (length <= limit / 3) return this
    var left = limit
    var end = 0
    while (end < length) {
        val point = codePointAt(end)
        left -= when {
            point < 0x80 -> 1
            point < 0x800 -> 2
            point < 0x10000 -> 3
            else -> 4
        }
        if (left < 0) break
        end += Character.charCount(point)
    }
    return substring(0, end)
}

internal data class WatchAlert(
    val key: String,
    val app: String,
    val title: String,
    val body: String,
    val time: Long,
    val expires: Long,
    val phone: String = "",
    val details: Boolean = false
) {
    val call get() = app == WatchApps.PHONE
    val endCall get() = call && title.isEmpty()
}

/** Confined to the main thread and discarded with the BLE session. */
internal class AlertOutbox {
    private val messages = java.util.ArrayDeque<WatchAlert>()
    private val calls = linkedMapOf<String, WatchAlert>()
    private val recent = linkedMapOf<String, Pair<Int, Long>>()
    private var displayed: WatchAlert? = null
    private var close: WatchAlert? = null

    fun post(item: WatchAlert, now: Long) {
        if (item.expires <= now) return
        if (item.call) {
            calls[item.key] = item
            close = null
            return
        }
        val fingerprint = 31 * item.title.hashCode() + item.body.hashCode()
        val previous = recent[item.key]
        if (previous != null && previous.first == fingerprint && now - previous.second < 3000) return
        recent[item.key] = fingerprint to now
        if (recent.size > 64) recent.remove(recent.keys.first())
        if (messages.size >= 32) messages.removeFirst()
        messages.addLast(item)
    }

    fun remove(key: String, now: Long) {
        if (calls.remove(key) != null && calls.isEmpty()) closeCall(now)
        val iterator = messages.iterator()
        while (iterator.hasNext()) if (iterator.next().key == key) iterator.remove()
        recent.remove(key)
    }

    fun reset(now: Long) {
        calls.clear()
        messages.clear()
        recent.clear()
        closeCall(now)
    }

    private fun closeCall(now: Long) {
        if (displayed != null) close = WatchAlert("", WatchApps.PHONE, "", "", 0, now + 30_000)
    }

    fun next(now: Long): WatchAlert? {
        close?.let {
            if (now < it.expires) return it
            displayed = null
            close = null
        }
        val incoming = calls.values.lastOrNull()
        if (incoming != null && incoming.expires > now) {
            val current = displayed
            if (incoming.key != current?.key || incoming.title != current.title ||
                incoming.phone != current.phone) return incoming
            // Keep 0x0401 for legacy watches and BLE-only incoming/end events. The second
            // write carries metadata only and uses the same timestamp as the original.
            if (!current.details && current.phone.isNotEmpty() && current.title != current.phone)
                return current.copy(details = true)
        }
        while (messages.isNotEmpty() && messages.first.expires <= now) messages.removeFirst()
        return messages.peekFirst()
    }

    fun sent(item: WatchAlert) {
        when {
            item.endCall -> { displayed = null; close = null }
            item.call -> displayed = item
            else -> messages.removeFirst()
        }
    }
}
