package com.mw.update4g17k

import android.content.Context

/**
 * Persists only the connection intent and the last selected watch identity.
 * Notification contents are never persisted.
 */
internal object UpdaterConnectionStore {

    data class Snapshot(
        val connectionDesired: Boolean,
        val deviceAddress: String?,
        val deviceName: String?
    )

    private const val PREFS_NAME = "update4g17k_ble_connection"
    private const val KEY_CONNECTION_DESIRED = "connection_desired"
    private const val KEY_DEVICE_ADDRESS = "device_address"
    private const val KEY_DEVICE_NAME = "device_name"

    fun read(context: Context): Snapshot {
        val preferences = context.applicationContext.getSharedPreferences(
            PREFS_NAME,
            Context.MODE_PRIVATE
        )
        return Snapshot(
            connectionDesired = preferences.getBoolean(KEY_CONNECTION_DESIRED, false),
            deviceAddress = preferences.getString(KEY_DEVICE_ADDRESS, null)
                ?.trim()
                ?.takeIf { it.isNotEmpty() },
            deviceName = preferences.getString(KEY_DEVICE_NAME, null)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        )
    }

    fun saveDesiredConnection(
        context: Context,
        deviceAddress: String,
        deviceName: String?
    ) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CONNECTION_DESIRED, true)
            .putString(KEY_DEVICE_ADDRESS, deviceAddress.trim())
            .putString(KEY_DEVICE_NAME, deviceName?.trim().orEmpty())
            .commit()
    }

    fun clearDesiredConnection(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CONNECTION_DESIRED, false)
            .remove(KEY_DEVICE_ADDRESS)
            .remove(KEY_DEVICE_NAME)
            .commit()
    }
}
