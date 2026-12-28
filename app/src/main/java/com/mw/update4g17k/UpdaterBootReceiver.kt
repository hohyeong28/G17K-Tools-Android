package com.mw.update4g17k

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat

class UpdaterBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        val snapshot = UpdaterConnectionStore.read(context)
        if (!snapshot.connectionDesired || snapshot.deviceAddress.isNullOrBlank()) {
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w("UpdaterBoot", "BLE reconnect skipped: BLUETOOTH_CONNECT is not granted")
            return
        }

        runCatching {
            UpdaterBleService.start(context)
        }.onFailure {
            Log.e("UpdaterBoot", "Unable to restore Updater BLE service", it)
        }
    }
}
