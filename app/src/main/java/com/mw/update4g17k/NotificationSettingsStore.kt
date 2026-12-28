package com.mw.update4g17k

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.provider.Telephony
import android.telecom.TelecomManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit

internal object NotificationSettingsStore {
    private fun prefs(context: Context) =
        context.getSharedPreferences("g17k_notifications", Context.MODE_PRIVATE)

    // Null means the user has never configured this feature. Leave the watch alone.
    fun read(context: Context): AlertSettings? {
        val p = prefs(context)
        if (!p.contains("calls")) return null
        return AlertSettings(p.getBoolean("calls", false), p.getBoolean("messages", false),
            p.getBoolean("sms", false), p.getStringSet("apps", null).orEmpty().toSet())
    }

    fun save(context: Context, value: AlertSettings) {
        prefs(context).edit {
            putBoolean("calls", value.calls)
            putBoolean("messages", value.messages)
            putBoolean("sms", value.sms)
            putStringSet("apps", value.apps.toSet())
        }
        WatchNotificationRelay.current?.refresh()
    }

    fun access(context: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 27) {
            context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(
                ComponentName(context, WatchNotificationListenerService::class.java))
        } else {
            context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
        }
    }.getOrDefault(false)

    fun smsPackage(context: Context) = runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull()
    fun dialer(context: Context) = runCatching {
        context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
    }.getOrNull()

    val phonePackages = setOf(
        "com.android.phone", "com.android.incallui", "com.android.dialer", "com.android.server.telecom",
        "com.google.android.dialer", "com.samsung.android.incallui", "com.samsung.android.dialer",
        "com.samsung.android.app.telephonyui", "com.android.contacts", "com.oneplus.dialer",
        "com.coloros.dialer", "com.miui.phone", "com.huawei.contacts"
    )
}
