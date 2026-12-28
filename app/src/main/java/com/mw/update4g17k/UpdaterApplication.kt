/* UpdaterApplication.kt */

package com.mw.update4g17k

import android.app.Application
import com.bestmafen.baseble.util.BleLog
import com.szabh.smable3.component.BleConnector

class UpdaterApplication : Application() {
    override fun onCreate() {
        super.onCreate()

        // The application initializes the SDK only. Connection/session ownership belongs to
        // UpdaterBleService so Activity removal does not tear down the BLE link.
        BleConnector.Builder(this)
            .supportLauncher(false)
            .supportFilterEmpty(false)
            .build()

        // The SDK logs entire write buffers (including notification text) as hex.
        // Keep connection and status diagnostics, suppress packet dumps.
        val previous = BleLog.mInterceptor
        BleLog.mInterceptor = { level, tag, message ->
            message.contains("WriteMessage(") || message.contains(" onCharacteristicWrite ->") ||
                message.startsWith("BleMessenger WritePacket failed") ||
                message.contains("SOS", ignoreCase = true) ||
                message.contains("CONTACT", ignoreCase = true) ||
                message.contains("ReadMessage(") || message.contains("onCharacteristicChanged") ||
                previous?.invoke(level, tag, message) == true
        }
    }
}
