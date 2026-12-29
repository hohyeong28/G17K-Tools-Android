package com.mw.update4g17k

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.format.DateFormat
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.szabh.smable3.BleKey
import com.szabh.smable3.BleKeyFlag
import com.szabh.smable3.component.BleCache
import com.szabh.smable3.component.BleConnector
import com.szabh.smable3.component.BleHandleCallback
import com.szabh.smable3.entity.BleAgpsPrerequisite
import com.szabh.smable3.entity.BleDeviceFile2
import com.szabh.smable3.entity.BleMapFileList
import com.szabh.smable3.entity.DeleteFileTransfer
import com.szabh.smable3.entity.FileTransfer
import com.szabh.smable3.entity.MultipleFileTransfer
import com.szabh.smable3.entity.BleDeviceInfo
import com.szabh.smable3.entity.BleSOSSettings
import com.szabh.smable3.entity.BleThirdPartyData
import com.szabh.smable3.entity.BleWorldClock
import com.szabh.smable3.entity.BleTime
import com.szabh.smable3.entity.BleTimeZone
import com.szabh.smable3.entity.Languages
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.nio.ByteOrder
import kotlin.concurrent.thread

class UpdaterBleService : Service() {

    companion object {
        const val ACTION_START = "com.mw.update4g17k.UpdaterBleService.START"
        const val ACTION_CONNECT = "com.mw.update4g17k.UpdaterBleService.CONNECT"
        const val ACTION_QUERY_STATUS = "com.mw.update4g17k.UpdaterBleService.QUERY_STATUS"
        const val ACTION_DISCONNECT = "com.mw.update4g17k.UpdaterBleService.DISCONNECT"
        const val ACTION_AGPS_STATUS = "com.mw.update4g17k.UpdaterBleService.AGPS_STATUS"

        const val EXTRA_STATUS = "status"
        const val EXTRA_DEVICE_ADDRESS = "device_address"
        const val EXTRA_DEVICE_NAME = "device_name"
        private const val EXTRA_FROM_QR = "from_qr"
        const val EXTRA_CONNECTION_DESIRED = "connection_desired"

        private const val BLE_DISPLAY_CONNECTED = "CONNECTED"
        private const val BLE_DISPLAY_DISCONNECTED = "DIS-CONNECTED"
        const val EXTRA_AGPS_STATUS = "agps_status"
        const val EXTRA_AGPS_TRANSFER_STATE = "agps_transfer_state"
        const val EXTRA_BLE_STATUS = "ble_status"
        const val EXTRA_BLE_CONNECTED = "ble_connected"
        const val EXTRA_SESSION_CONNECTED = "session_connected"

        const val AGPS_STATE_IDLE = "IDLE"
        const val AGPS_STATE_PENDING = "PENDING"
        const val AGPS_STATE_RUNNING = "RUNNING"
        const val AGPS_STATE_DONE = "DONE"
        const val AGPS_STATE_FAILED = "FAILED"

        private const val TAG = "Updater"
        private const val AGPS_LOG = "[AGPS]"

        private const val NOTIFICATION_CHANNEL_ID = "update4g17k_ble_service"
        private const val NOTIFICATION_ID = 13001

        private const val AGPS_CACHE_FILE_PREFIX = "update4g17k_agps"
        private const val AGPS_MAX_FILE_BYTES = 8 * 1024 * 1024
        private const val AGPS_DOWNLOAD_TIMEOUT_MS = 15000
        private const val AGPS_SOCKET_HOST = "121.41.40.95"
        private const val AGPS_SOCKET_PORT = 2621
        private const val AGPS_SOCKET_TIMEOUT_MS = 5000

        private const val AGPS_PUSH_DELAY_MS = 500L
        private const val AGPS_STREAM_TIMEOUT_MS = 30_000L

        private const val AGPS_TRIGGER_PREREQUISITE_PUSH = "prerequisite-push"
        private const val AGPS_TRIGGER_WATCH_FILE_REQUEST = "watch-file-request"

        private val files = WatchFiles()
        internal fun agpsBusy() = files.agpsRunning

        internal fun <T> withWatch(action: (String, DbIo) -> T): T {
            val gatt = BleConnector.mBluetoothGatt ?: error("먼저 워치를 연결하세요.")
            check(!BleConnector.isSendStream()) { "BLE 파일 전송 후 다시 시도하세요." }
            val key = BleKey.MULTIPLE_FILES_CONTROLLER
            val commands = WatchFiles.Commands(
                connected = { BleConnector.isAvailable() && BleConnector.mBluetoothGatt === gatt },
                // The SDK calls 0x40 RESET. On the multi-file key it is directory QUERY.
                queryMusic = { BleConnector.sendData(key, BleKeyFlag.RESET, it) },
                deleteMusic = { BleConnector.sendData(key, BleKeyFlag.DELETE, it) },
                select = { path ->
                    val payload = DeleteFileTransfer().apply { mFileName = path }.toByteArray()
                    BleConnector.sendData(key, BleKeyFlag.READ, payload)
                },
                read = { offset ->
                    BleConnector.sendInt32(BleKey.FILE_TRANSFER, BleKeyFlag.READ, offset, ByteOrder.BIG_ENDIAN)
                },
                create = { path, size ->
                    val dir = MultipleFileTransfer(mFilesTotalSize = size, mFileName = path)
                    BleConnector.sendData(key, BleKeyFlag.CREATE, dir.toByteArray())
                },
                prepare = { path, bytes ->
                    val file = FileTransfer(mFileName = path, mCRC16 = streamCrc(bytes), mFileByteArray = bytes)
                    BleConnector.sendData(key, BleKeyFlag.UPDATE, file.toByteArray())
                },
                stream = { bytes -> BleConnector.sendStream(BleKey.FILE_TRANSFER, bytes) },
                readPower = { BleConnector.sendData(BleKey.POWER, BleKeyFlag.READ) },
                readUiVersion = { BleConnector.sendData(BleKey.UI_PACK_VERSION, BleKeyFlag.READ) },
                readFirmware = { BleConnector.sendData(BleKey.FIRMWARE_VERSION, BleKeyFlag.READ) },
                readFaces = { BleConnector.sendData(BleKey.WATCHFACE_ID, BleKeyFlag.READ) },
                face = { bytes -> BleConnector.sendStream(BleKey.WATCH_FACE, bytes) },
                ui = { bytes -> BleConnector.sendStream(BleKey.UI_FILE, bytes) },
                ota = { bytes -> BleConnector.sendStream(BleKey.OTA_FILE, bytes) }
            )
            return files.session(commands) { io -> action(gatt.device.address, io) }
        }

        fun start(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, UpdaterBleService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(appContext, intent)
        }

        fun connect(
            context: Context,
            deviceAddress: String,
            deviceName: String?,
            fromQr: Boolean = false
        ) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, UpdaterBleService::class.java).apply {
                action = ACTION_CONNECT
                putExtra(EXTRA_DEVICE_ADDRESS, deviceAddress)
                putExtra(EXTRA_DEVICE_NAME, deviceName)
                putExtra(EXTRA_FROM_QR, fromQr)
            }
            ContextCompat.startForegroundService(appContext, intent)
        }

        fun queryStatus(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, UpdaterBleService::class.java).apply {
                action = ACTION_QUERY_STATUS
            }
            ContextCompat.startForegroundService(appContext, intent)
        }

        fun disconnect(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, UpdaterBleService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            ContextCompat.startForegroundService(appContext, intent)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val finder by lazy { PhoneFinder(this) }
    private val clocks by lazy { ClockSchedule(this) }
    @Volatile private var settings: SettingsBridge? = null

    private fun endSettingsSession() {
        settings = null
        SettingsBridge.detach()
        val stop = Runnable {
            finder.stop()
            clocks.disconnect()
        }
        if (Looper.myLooper() === Looper.getMainLooper()) stop.run() else mainHandler.post(stop)
        files.sessionChanged()
    }

    private val notifications = WatchNotificationRelay(this, files) {
        !serviceDestroying && sessionConnected && hasBluetoothConnectPermission() && targetReady()
    }

    @Volatile
    private var bleConnected = false

    @Volatile
    private var sessionConnected = false

    @Volatile
    private var connectionDesired = false

    @Volatile
    private var targetDeviceAddress: String? = null

    @Volatile
    private var targetDeviceName: String? = null

    @Volatile
    private var sessionDefaultsSent = false

    @Volatile
    private var serviceDestroying = false

    @Volatile
    private var explicitStopStatus: String? = null

    @Volatile private var weatherLocationEnabled = false
    private val weather = WeatherSync(this, files,
        locationService = { weatherLocationEnabled },
        ready = { !serviceDestroying && sessionConnected && hasBluetoothConnectPermission() && targetReady() },
        busy = {
            agpsPushPendingAfterPrerequisite || agpsPushScheduled || agpsTransferRunning ||
                FirmwareOta.state?.running == true || MusicTransfer.state?.running == true ||
                FaceTransfer.state?.running == true || BleConnector.isSendStream() ||
                notifications.hasPriorityTraffic()
        })

    private val agpsTransferRunning get() = files.agpsRunning

    @Volatile
    private var agpsTransferState = AGPS_STATE_IDLE

    @Volatile
    private var agpsStreamTimedOut = false

    @Volatile
    private var agpsPushPendingAfterPrerequisite = false

    @Volatile
    private var agpsPushScheduled = false

    private var pendingAgpsPushRunnable: Runnable? = null
    private var agpsStreamTimeoutRunnable: Runnable? = null
    private val reconnect = BleReconnect(
        post = { job, delay -> mainHandler.postDelayed(job, delay) },
        remove = { mainHandler.removeCallbacks(it) },
        enabled = ::canReconnect,
        ready = ::targetReady,
        reset = ::resetLink,
        connect = ::connectToSavedDevice,
        nowMs = android.os.SystemClock::elapsedRealtime
    )
    private var bluetoothStateReceiverRegistered = false

    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return

            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_ON -> {
                    Log.i(TAG, "Bluetooth adapter is ON")
                    if (connectionDesired) {
                        reconnect.resume("bluetooth-on", 750L)
                    }
                    broadcastCurrentStatus()
                }

                BluetoothAdapter.STATE_TURNING_OFF,
                BluetoothAdapter.STATE_OFF -> {
                    reconnect.cancel()
                    weather.disconnect()
                    notifications.disconnect()
                    endSettingsSession()
                    sessionConnected = false
                    bleConnected = false
                    sessionDefaultsSent = false
                    Log.i(TAG, "Bluetooth adapter is OFF")
                    broadcastStatus(
                        ble = BLE_DISPLAY_DISCONNECTED,
                        agps = if (connectionDesired) {
                            "Bluetooth is off; reconnect will resume when enabled"
                        } else {
                            "Bluetooth is off"
                        },
                        agpsState = agpsTransferState
                    )
                }
            }
        }
    }

    private val callback = object : BleHandleCallback {
        override fun onFindPhone(start: Boolean) {
            val origin = settings ?: return
            mainHandler.post {
                if (origin === settings && !serviceDestroying && sessionConnected &&
                    hasBluetoothConnectPermission() && targetReady()) finder.onRequest(start)
            }
        }

        override fun onBleThirdPartyDataUpdate(thirdPartyData: BleThirdPartyData) {
            settings?.sosNameData(thirdPartyData.mType, thirdPartyData.mSize, thirdPartyData.mIndex, thirdPartyData.mData)
        }

        override fun onReadSOSSettings(sosSettings: BleSOSSettings) {
            settings?.sos(sosSettings, false)
        }

        override fun onSOSSettingsUpdate(sosSettings: BleSOSSettings) {
            settings?.sos(sosSettings, true)
        }

        override fun onReadWorldClock(clocks: List<BleWorldClock>) {
            settings?.cities(clocks)
        }

        override fun onWorldClockDelete(id: Int) {
            settings?.removed(id)
        }

        override fun onReadWeatherRealTime(status: Boolean) {
            if (status) mainHandler.post { weather.watchRequest() }
        }


        override fun onDeviceConnecting(status: Boolean) {
            mainHandler.post {
                if (!connectionDesired || serviceDestroying) return@post
                Log.d(TAG, "SDK connecting=$status ${sdkState()}")
                if (status && !targetReady()) reconnect.resume("sdk reconnect", 0L)
            }
        }

        override fun onDeviceConnected(device: BluetoothDevice) {
            if (!connectionDesired || !device.address.equals(targetDeviceAddress, true)) return
            bleConnected = true
            Log.i(TAG, "$AGPS_LOG service observed BLE connected: ${device.address}")
            broadcastStatus(
                ble = BLE_DISPLAY_CONNECTED,
                agps = "Service active; BLE connected",
                agpsState = agpsTransferState
            )
        }

        override fun onIdentityCreate(status: Boolean, deviceInfo: BleDeviceInfo?) {
            if (status) mainHandler.post { reconnect.identityCreated() }
        }

        override fun onIdentityDeleteByDevice(isDevice: Boolean) {
            Log.w(TAG, "Watch identity was deleted by device isDevice=$isDevice")
            val address = BleConnector.mBluetoothGatt?.device?.address ?: targetDeviceAddress
            mainHandler.post {
                if (!connectionDesired || serviceDestroying || address == null ||
                    !address.equals(targetDeviceAddress, true) || reconnect.waitingForQrRetry) return@post
                handleWatchIdentityDeletedByDevice(isDevice)
            }
        }

        override fun onReadMultiFileTransfer(info: BleMapFileList) {
            files.musicPageReply(info.mBytes)
        }

        override fun onDeleteFileResponse(state: Int) {
            files.songDeletedReply(state)
        }

        override fun onMultiFileTransferResponse(state: Int) {
            files.writeReply(state)
        }

        override fun onMultiFileTransferReadFile(state: Int) {
            files.pathReply(state)
        }

        override fun onReadDeviceFileV2(deviceFile: BleDeviceFile2) {
            files.dataReply(deviceFile.mFileSize, deviceFile.mOffsetValue, deviceFile.mFileContent)
        }

        override fun onReadWatchFaceId(value: com.szabh.smable3.entity.BleWatchFaceId) {
            files.faceIdsReply(value.mIdList)
        }

        override fun onReadFirmwareVersion(version: String) {
            files.firmwareReply(version)
        }

        override fun onReadUiPackVersion(version: String) {
            files.uiVersionReply(version)
        }

        override fun onReadPower(power: Int) {
            files.powerReply(power)
        }

        override fun onCommandSendTimeout(bleKey: BleKey, bleKeyFlag: BleKeyFlag) {
            settings?.timedOut(bleKey)
            if (bleKeyFlag == BleKeyFlag.UPDATE &&
                (bleKey == BleKey.WEATHER_FORECAST2 || bleKey == BleKey.WEATHER_REALTIME2)) {
                mainHandler.post { weather.reply(bleKey, false, timedOut = true) }
            }
            if (bleKey == BleKey.WATCHFACE_ID && bleKeyFlag == BleKeyFlag.READ) files.faceIdsReply(null)
            if (bleKey == BleKey.WATCH_FACE) files.faceProgress(false, -1, 0, 0)
            if (bleKey == BleKey.UI_FILE) files.otaProgress(false, -1, 0, 0, OtaKind.UI)
            if (bleKey == BleKey.OTA_FILE) files.otaProgress(false, -1, 0, 0)
            if (bleKey == BleKey.FIRMWARE_VERSION && bleKeyFlag == BleKeyFlag.READ) files.firmwareReply(null)
            if (bleKey == BleKey.UI_PACK_VERSION && bleKeyFlag == BleKeyFlag.READ) files.uiVersionReply(null)
            if (bleKey == BleKey.POWER && bleKeyFlag == BleKeyFlag.READ) files.powerReply(null)
            if (bleKey == BleKey.MULTIPLE_FILES_CONTROLLER || bleKey == BleKey.FILE_TRANSFER) {
                files.failed("워치 파일 응답 시간 초과 ($bleKey). 워치를 다시 연결하세요.")
            }
        }

        override fun onSessionStateChange(status: Boolean) {
            if (status && !targetReady()) return
            mainHandler.post {
                if (serviceDestroying || !connectionDesired) return@post
                if (status && targetReady()) reconnect.sessionReady()
                else reconnect.resume("session lost", 750L)
            }
            endSettingsSession()
            sessionConnected = status
            FirmwareOta.sessionChanged(status)
            sessionDefaultsSent = false

            if (status) {
                bleConnected = true
                initializeSessionDefaults()
                broadcastStatus(
                    ble = BLE_DISPLAY_CONNECTED,
                    agps = "Service active; session connected",
                    agpsState = agpsTransferState
                )
            } else {
                bleConnected = false
                mainHandler.post {
                    weather.disconnect()
                    notifications.disconnect()
                }
                files.endAgps()
                agpsStreamTimedOut = false
                cancelAgpsStreamTimeout()
                agpsTransferState = AGPS_STATE_IDLE
                agpsPushPendingAfterPrerequisite = false
                cancelScheduledAgpsPush()

                val statusText = if (connectionDesired) {
                    "Session disconnected; automatic reconnect active. ${sdkState()}"
                } else {
                    "Session disconnected"
                }
                broadcastStatus(
                    ble = BLE_DISPLAY_DISCONNECTED,
                    agps = statusText,
                    agpsState = AGPS_STATE_IDLE
                )

            }
        }

        override fun onRequestAgpsPrerequisite() {
            Log.i(
                TAG,
                "$AGPS_LOG prerequisite request received from watch; use as AGPS file push trigger"
            )

            agpsPushPendingAfterPrerequisite = true
            setAgpsStatus("Prerequisite request received; push pending", AGPS_STATE_PENDING)
            sendAgpsPrerequisite()
        }

        override fun onDeviceRequestAGpsFile(url: String) {
            Log.i(
                TAG,
                "$AGPS_LOG AGPS file request received from watch type=${BleCache.mAGpsType} url='$url'"
            )

            agpsPushPendingAfterPrerequisite = false
            cancelScheduledAgpsPush()

            setAgpsStatus("File request received: ${agpsTypeName(BleCache.mAGpsType)}", AGPS_STATE_PENDING)
            requestAgpsFileTransfer(url, AGPS_TRIGGER_WATCH_FILE_REQUEST)
        }

        override fun onCommandReply(key: BleKey, flag: BleKeyFlag, status: Boolean) {
            settings?.command(key, flag, status)
            if (flag == BleKeyFlag.UPDATE &&
                (key == BleKey.WEATHER_FORECAST2 || key == BleKey.WEATHER_REALTIME2)) {
                mainHandler.post { weather.reply(key, status) }
            }
            if (!status && key == BleKey.WATCHFACE_ID && flag == BleKeyFlag.READ) files.faceIdsReply(null)
            if (!status && key == BleKey.WATCH_FACE) files.faceProgress(false, -2, 0, 0)
            if (!status && key == BleKey.UI_FILE) files.otaProgress(false, -2, 0, 0, OtaKind.UI)
            if (!status && key == BleKey.OTA_FILE) files.otaProgress(false, -2, 0, 0)
            if (!status && key == BleKey.FIRMWARE_VERSION && flag == BleKeyFlag.READ) files.firmwareReply(null)
            if (!status && key == BleKey.UI_PACK_VERSION && flag == BleKeyFlag.READ) files.uiVersionReply(null)
            if (!status && key == BleKey.POWER && flag == BleKeyFlag.READ) files.powerReply(null)
            if (!status &&
                (key == BleKey.MULTIPLE_FILES_CONTROLLER || key == BleKey.FILE_TRANSFER)) {
                files.failed("워치가 파일 작업을 거부했습니다 ($key). 워치를 다시 연결하세요.")
            }
            Log.d(TAG, "$AGPS_LOG onCommandReply key=$key flag=$flag status=$status")

            if (key == BleKey.AGPS_PREREQUISITE || key == BleKey.AGPS_FILE || key == BleKey.AGPS_FILE2) {
                setAgpsStatus("Reply: $key / $flag / $status")

                if (key == BleKey.AGPS_PREREQUISITE && flag == BleKeyFlag.UPDATE) {
                    if (status && agpsPushPendingAfterPrerequisite) {
                        agpsPushPendingAfterPrerequisite = false
                        scheduleAgpsFilePush("AGPS_PREREQUISITE trigger")
                    } else if (!status) {
                        agpsPushPendingAfterPrerequisite = false
                        cancelScheduledAgpsPush()
                        Log.w(TAG, "$AGPS_LOG prerequisite update failed; AGPS file push canceled")
                        setAgpsStatus("Prerequisite failed; push canceled", AGPS_STATE_FAILED)
                    }
                }
            }
        }

        override fun onStreamProgress(
            status: Boolean,
            errorCode: Int,
            total: Int,
            completed: Int,
            bleKey: BleKey
        ) {
            if (bleKey == BleKey.APP_FILE) {
                settings?.sosNameProgress(status, errorCode, total, completed)
                return
            }
            if (bleKey == BleKey.CONTACT) {
                settings?.contacts(status, total, completed)
                return
            }
            if (bleKey == BleKey.WATCH_FACE) {
                files.faceProgress(status, errorCode, total, completed)
                return
            }
            if (bleKey == BleKey.UI_FILE) {
                files.otaProgress(status, errorCode, total, completed, OtaKind.UI)
                return
            }
            if (bleKey == BleKey.OTA_FILE) {
                files.otaProgress(status, errorCode, total, completed)
                return
            }
            if (bleKey == BleKey.FILE_TRANSFER) {
                files.progress(status, errorCode, total, completed)
                return
            }
            if (bleKey != BleKey.AGPS_FILE && bleKey != BleKey.AGPS_FILE2) {
                return
            }

            if (agpsStreamTimedOut) {
                Log.w(
                    TAG,
                    "$AGPS_LOG ignore late stream progress after timeout " +
                        "key=$bleKey status=$status completed=$completed total=$total"
                )
                return
            }

            val done = total > 0 && completed >= total
            val percent = if (total > 0) {
                (completed * 100 / total).coerceIn(0, 100)
            } else {
                0
            }

            Log.i(
                TAG,
                "$AGPS_LOG stream progress key=$bleKey status=$status error=$errorCode " +
                    "completed=$completed total=$total percent=$percent%"
            )

            val nextState = when {
                !status -> AGPS_STATE_FAILED
                done -> AGPS_STATE_DONE
                else -> AGPS_STATE_RUNNING
            }

            setAgpsStatus(
                text = when {
                    !status -> "Transfer failed: err=$errorCode $completed/$total"
                    done -> "Transfer complete: $completed/$total"
                    total > 0 -> "Transfer: $percent% $completed/$total"
                    else -> "Transfer: $completed bytes"
                },
                state = nextState
            )

            if (!status || done) {
                cancelAgpsStreamTimeout()
                files.endAgps()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startConnectedDeviceForeground("BLE service running")

        val snapshot = UpdaterConnectionStore.read(this)
        connectionDesired = snapshot.connectionDesired
        targetDeviceAddress = snapshot.deviceAddress
        targetDeviceName = snapshot.deviceName

        BleConnector.addHandleCallback(callback)
        registerBluetoothStateReceiver()

        sessionConnected = targetReady()
        bleConnected = sessionConnected
        if (sessionConnected) {
            initializeSessionDefaults()
        }

        setAgpsStatus("Service started", AGPS_STATE_IDLE)
        if (connectionDesired) {
            reconnect.resume("service-create", 0L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startConnectedDeviceForeground(buildForegroundStatusText())

        when (intent?.action) {
            ACTION_CONNECT -> {
                val address = intent.getStringExtra(EXTRA_DEVICE_ADDRESS).orEmpty().trim()
                val name = intent.getStringExtra(EXTRA_DEVICE_NAME)?.trim()
                handleConnectRequest(address, name, intent.getBooleanExtra(EXTRA_FROM_QR, false))
            }

            ACTION_DISCONNECT -> disconnectAndReset()
            ACTION_QUERY_STATUS -> broadcastCurrentStatus()
            ACTION_START, null -> {
                restoreConnectionSnapshot()
                if (connectionDesired) {
                    reconnect.resume("service-start", 0L)
                }
                broadcastCurrentStatus()
            }
        }

        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Removing the task (including recent-apps "Close all") must not close GATT.
        // The active SMA connector remains the only transient reconnect owner in this process.
        setAgpsStatus("Service remains active after app screen closed", agpsTransferState)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        serviceDestroying = true
        weather.close()
        notifications.disconnect()
        endSettingsSession()
        finder.close()
        cancelScheduledAgpsPush()
        cancelAgpsStreamTimeout()
        reconnect.cancel()
        unregisterBluetoothStateReceiver()
        BleConnector.removeHandleCallback(callback)
        files.endAgps()
        agpsStreamTimedOut = false
        agpsTransferState = AGPS_STATE_IDLE
        sessionConnected = false
        bleConnected = false
        broadcastStatus(
            ble = BLE_DISPLAY_DISCONNECTED,
            agps = explicitStopStatus ?: "Service stopped",
            agpsState = AGPS_STATE_IDLE
        )
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun registerBluetoothStateReceiver() {
        if (bluetoothStateReceiverRegistered) return
        ContextCompat.registerReceiver(
            this,
            bluetoothStateReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED
        )
        bluetoothStateReceiverRegistered = true
    }

    private fun unregisterBluetoothStateReceiver() {
        if (!bluetoothStateReceiverRegistered) return
        runCatching { unregisterReceiver(bluetoothStateReceiver) }
        bluetoothStateReceiverRegistered = false
    }

    private fun restoreConnectionSnapshot() {
        val snapshot = UpdaterConnectionStore.read(this)
        connectionDesired = snapshot.connectionDesired
        targetDeviceAddress = snapshot.deviceAddress
        targetDeviceName = snapshot.deviceName
    }

    private fun handleConnectRequest(address: String, name: String?, fromQr: Boolean) {
        explicitStopStatus = null
        if (!BluetoothAdapter.checkBluetoothAddress(address)) {
            Log.e(TAG, "Invalid BLE address requested: $address")
            broadcastStatus(
                ble = BLE_DISPLAY_DISCONNECTED,
                agps = "Invalid BLE address",
                agpsState = agpsTransferState
            )
            return
        }

        val previous = connectionDesired || BleConnector.isConnecting ||
            BleConnector.mBluetoothGatt != null || BleConnector.isAvailable()
        connectionDesired = true
        targetDeviceAddress = address
        targetDeviceName = name?.takeIf { it.isNotBlank() }
        UpdaterConnectionStore.saveDesiredConnection(this, address, targetDeviceName)

        reconnect.select(previous, fromQr)
        sessionConnected = targetReady()
        bleConnected = sessionConnected

        broadcastStatus(
            ble = if (sessionConnected) BLE_DISPLAY_CONNECTED else BLE_DISPLAY_DISCONNECTED,
            agps = if (sessionConnected) "Already connected" else "Connecting to ${displayTargetDevice()}",
            agpsState = agpsTransferState
        )
    }

    private fun targetReady(): Boolean = connectionDesired && BleConnector.isAvailable() &&
        BleConnector.mBluetoothGatt?.device?.address?.equals(targetDeviceAddress, true) == true

    private fun sdkState() = "target=$targetDeviceAddress connecting=${BleConnector.isConnecting} " +
        "available=${BleConnector.isAvailable()} gatt=${BleConnector.mBluetoothGatt?.device?.address}"

    private fun canReconnect(): Boolean {
        if (serviceDestroying || !connectionDesired) return false
        val reason = when {
            !hasBluetoothConnectPermission() -> "Bluetooth permission required"
            getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled != true -> "Bluetooth is off"
            else -> return true
        }
        broadcastStatus(ble = BLE_DISPLAY_DISCONNECTED, agps = reason)
        return false
    }

    private fun resetLink(reason: String) {
        val before = sdkState()
        weather.disconnect()
        notifications.disconnect()
        endSettingsSession()
        bleConnected = false
        sessionConnected = false
        sessionDefaultsSent = false
        val failure = runCatching {
            BleConnector.isAutoReconnect(false)
            BleConnector.closeConnection(true)
        }.exceptionOrNull()
        val result = if (failure == null) "reset" else "reset failed: ${failure.message}"
        val message = "BLE $reason; $result. $before"
        Log.w(TAG, message, failure)
        broadcastStatus(ble = BLE_DISPLAY_DISCONNECTED, agps = message)
    }

    @SuppressLint("MissingPermission")
    private fun connectToSavedDevice(reason: String) {
        val address = targetDeviceAddress
        if (address.isNullOrBlank() || !BluetoothAdapter.checkBluetoothAddress(address)) {
            reconnect.cancel()
            Log.w(TAG, "Connection desired but no valid saved address")
            broadcastStatus(
                ble = BLE_DISPLAY_DISCONNECTED,
                agps = "Saved watch address is unavailable",
                agpsState = agpsTransferState
            )
            return
        }

        if (BleConnector.isConnecting || (bleConnected && BleConnector.mBluetoothGatt?.device?.address == address)) {
            // SDK already owns the retry. The 15-second deadline remains armed.
            broadcastStatus(ble = BLE_DISPLAY_DISCONNECTED, agps = "SDK reconnecting ($reason). ${sdkState()}")
            return
        }

        runCatching {
            BleConnector.setAddress(address)
            BleConnector.isAutoReconnect(true)
            BleConnector.setReconnectMaxPeriod(40)
            BleConnector.connect(true)
        }.onSuccess {
            Log.i(TAG, "BLE connect requested reason=$reason target=$address")
            broadcastStatus(
                ble = BLE_DISPLAY_DISCONNECTED,
                agps = "Connecting ($reason). ${sdkState()}",
                agpsState = agpsTransferState
            )
        }.onFailure {
            Log.e(TAG, "BLE connect request failed reason=$reason target=$address", it)
            broadcastStatus(
                ble = BLE_DISPLAY_DISCONNECTED,
                agps = "Connection request failed: ${it.message}. ${sdkState()}",
                agpsState = agpsTransferState
            )
            reconnect.cancel()
            resetLink("connect exception")
            reconnect.resume("retry-after-error", 2_000L)
        }
    }

    private fun handleWatchIdentityDeletedByDevice(isDevice: Boolean) {
        weather.disconnect()
        notifications.disconnect()
        // A stale binding can be rejected just after the SDK announces a QR session.
        // Keep the selected address only for that initial, one-shot recovery.
        val retry = reconnect.retryInitialQr()
        if (!retry) {
            UpdaterConnectionStore.clearDesiredConnection(this)
            connectionDesired = false
            targetDeviceAddress = null
            targetDeviceName = null
            reconnect.cancel()
        }
        endSettingsSession()
        cancelScheduledAgpsPush()
        cancelAgpsStreamTimeout()

        files.endAgps()
        agpsTransferState = AGPS_STATE_IDLE
        agpsPushPendingAfterPrerequisite = false
        agpsPushScheduled = false
        bleConnected = false
        sessionConnected = false
        sessionDefaultsSent = false

        runCatching {
            if (BleConnector.isSendStream()) {
                BleConnector.stopStream()
            }
            BleConnector.isAutoReconnect(false)
            BleConnector.unbind()
            BleConnector.closeConnection(true)
        }.onFailure {
            Log.w(TAG, "SDK cleanup after device identity delete failed", it)
        }

        if (retry) {
            broadcastStatus(
                ble = BLE_DISPLAY_DISCONNECTED,
                agps = "Initial QR connection failed; retrying same watch in 2s (1/1)",
                agpsState = AGPS_STATE_IDLE
            )
            return
        }

        explicitStopStatus = if (isDevice) {
            "Watch reset/unbound; scan and connect again"
        } else {
            "Watch identity removed; scan and connect again"
        }
        broadcastStatus(
            ble = BLE_DISPLAY_DISCONNECTED,
            agps = explicitStopStatus,
            agpsState = AGPS_STATE_IDLE
        )
        stopServiceAfterExplicitDisconnect()
    }

    private fun disconnectAndReset() {
        weather.disconnect()
        notifications.disconnect()
        Log.i(TAG, "$AGPS_LOG user requested BLE disconnect/reset")

        UpdaterConnectionStore.clearDesiredConnection(this)
        endSettingsSession()
        connectionDesired = false
        targetDeviceAddress = null
        targetDeviceName = null
        reconnect.cancel()
        cancelScheduledAgpsPush()
        cancelAgpsStreamTimeout()

        files.endAgps()
        agpsTransferState = AGPS_STATE_IDLE
        agpsPushPendingAfterPrerequisite = false
        agpsPushScheduled = false
        bleConnected = false
        sessionConnected = false
        sessionDefaultsSent = false

        runCatching {
            if (BleConnector.isSendStream()) {
                BleConnector.stopStream()
            }
            BleConnector.isAutoReconnect(false)
            BleConnector.closeConnection(true)
        }.onFailure {
            Log.w(TAG, "$AGPS_LOG SDK disconnect failed", it)
        }

        explicitStopStatus = "Disconnected by user; automatic reconnect disabled"
        broadcastStatus(
            ble = BLE_DISPLAY_DISCONNECTED,
            agps = explicitStopStatus,
            agpsState = AGPS_STATE_IDLE
        )

        stopServiceAfterExplicitDisconnect()
    }

    private fun stopServiceAfterExplicitDisconnect() {
        mainHandler.postDelayed({
            if (connectionDesired || serviceDestroying) return@postDelayed
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            stopSelf()
        }, 250L)
    }

    private fun initializeSessionDefaults() {
        if (!sessionConnected || sessionDefaultsSent || !BleConnector.isAvailable()) return
        sessionDefaultsSent = true
        val address = targetDeviceAddress ?: return
        val bridge = SettingsBridge.attach(address) {
            !serviceDestroying && sessionConnected && hasBluetoothConnectPermission() && targetReady()
        }
        settings = bridge

        val results = linkedMapOf<String, Boolean>()
        results["time-zone"] = BleConnector.sendObject(
            BleKey.TIME_ZONE,
            BleKeyFlag.UPDATE,
            BleTimeZone()
        )
        results["time"] = BleConnector.sendObject(
            BleKey.TIME,
            BleKeyFlag.UPDATE,
            BleTime.local()
        )
        results["hour-system"] = BleConnector.sendInt8(
            BleKey.HOUR_SYSTEM,
            BleKeyFlag.UPDATE,
            if (DateFormat.is24HourFormat(this)) 0 else 1
        )
        results["language"] = BleConnector.sendInt8(
            BleKey.LANGUAGE,
            BleKeyFlag.UPDATE,
            Languages.languageToCode()
        )
        // POWER has no request ID. Query on demand to avoid stale startup replies.
        // Likewise, read FIRMWARE_VERSION only for the explicit button request.

        Log.i(TAG, "session defaults sent: $results")
        mainHandler.post {
            if (settings !== bridge || serviceDestroying || !sessionConnected) return@post
            notifications.connect()
            weather.connect()
            clocks.connect(bridge, address)
        }
    }


    private fun hasBluetoothConnectPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
    }

    private fun displayTargetDevice(): String {
        val name = targetDeviceName?.takeIf { it.isNotBlank() }
        val address = targetDeviceAddress?.takeIf { it.isNotBlank() }
        return listOfNotNull(name, address).joinToString(" / ").ifBlank { "watch" }
    }

    private fun buildForegroundStatusText(): String {
        return when {
            sessionConnected -> "Connected: ${displayTargetDevice()}"
            connectionDesired -> "Reconnecting: ${displayTargetDevice()}"
            else -> "BLE service ready"
        }
    }

    private fun startConnectedDeviceForeground(status: String) {
        val notification = buildNotification(status)
        val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        // Promote only while the activity is visible. A boot/background start
        // can still run BLE, without requesting always-on location permission.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasLocationPermission() &&
            (weatherLocationEnabled || WeatherSync.visible)) {
            try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification,
                    device or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                weatherLocationEnabled = true
                return
            } catch (_: SecurityException) {
                Log.w(TAG, "Location foreground service unavailable, keeping BLE active")
            }
        }
        weatherLocationEnabled = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, device)
    }

    private fun sendAgpsPrerequisite() {
        val position = getAgpsPosition()
        val prerequisite = BleAgpsPrerequisite(
            position.longitude.toFloat(),
            position.latitude.toFloat(),
            position.altitude
        )

        val ok = BleConnector.sendObject(
            BleKey.AGPS_PREREQUISITE,
            BleKeyFlag.UPDATE,
            prerequisite
        )

        Log.i(
            TAG,
            "$AGPS_LOG prerequisite response sent ok=$ok " +
                "lat=${position.latitude} lon=${position.longitude} " +
                "alt=${position.altitude} source=${position.source}"
        )
        setAgpsStatus("Prerequisite sent: $ok / ${position.source}", if (ok) AGPS_STATE_PENDING else AGPS_STATE_FAILED)
    }

    private fun scheduleAgpsFilePush(reason: String) {
        if (agpsTransferRunning) {
            Log.i(TAG, "$AGPS_LOG phone-push skipped: transfer already running reason=$reason")
            setAgpsStatus("Push skipped: transfer running", AGPS_STATE_RUNNING)
            return
        }

        if (agpsPushScheduled) {
            Log.i(TAG, "$AGPS_LOG phone-push skipped: already scheduled reason=$reason")
            setAgpsStatus("Push already scheduled", AGPS_STATE_PENDING)
            return
        }

        agpsPushScheduled = true
        Log.i(TAG, "$AGPS_LOG phone-push scheduled reason=$reason delay=${AGPS_PUSH_DELAY_MS}ms")
        setAgpsStatus("Push scheduled: $reason", AGPS_STATE_PENDING)

        val runnable = Runnable {
            agpsPushScheduled = false
            pendingAgpsPushRunnable = null
            startAgpsFilePush(reason)
        }
        pendingAgpsPushRunnable = runnable
        mainHandler.postDelayed(runnable, AGPS_PUSH_DELAY_MS)
    }

    private fun cancelScheduledAgpsPush() {
        pendingAgpsPushRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingAgpsPushRunnable = null
        agpsPushScheduled = false
    }

    private fun startAgpsFilePush(reason: String) {
        if (agpsTransferRunning) {
            Log.i(TAG, "$AGPS_LOG phone-push start ignored: transfer already running")
            setAgpsStatus("Push ignored: transfer running", AGPS_STATE_RUNNING)
            return
        }

        val agpsType = BleCache.mAGpsType
        val agpsName = agpsTypeName(agpsType)

        Log.i(
            TAG,
            "$AGPS_LOG phone-push file transfer start reason=$reason " +
                "type=$agpsType($agpsName) url='${BleCache.mAGpsFileUrl.orEmpty()}'"
        )

        setAgpsStatus("Phone push file start: $agpsName", AGPS_STATE_PENDING)
        requestAgpsFileTransfer("", AGPS_TRIGGER_PREREQUISITE_PUSH)
    }

    private fun requestAgpsFileTransfer(requestUrl: String, trigger: String) {
        val session = BleConnector.mBluetoothGatt
        if (FirmwareOta.state?.running == true) {
            mainHandler.postDelayed({
                if (!serviceDestroying && sessionConnected && session != null &&
                    BleConnector.mBluetoothGatt === session) requestAgpsFileTransfer(requestUrl, trigger)
            }, 1_000L)
            return
        }
        val started = files.startAgps {
            mainHandler.post {
                if (!serviceDestroying && sessionConnected && BleConnector.isAvailable() &&
                    session != null && BleConnector.mBluetoothGatt === session) {
                    requestAgpsFileTransfer(requestUrl, trigger)
                }
            }
        }
        if (!started) {
            Log.i(TAG, "$AGPS_LOG file channel busy: trigger=$trigger")
            return
        }
        agpsStreamTimedOut = false

        val agpsType = BleCache.mAGpsType
        val agpsName = agpsTypeName(agpsType)

        Log.i(
            TAG,
            "$AGPS_LOG file transfer preparation started type=$agpsType($agpsName) trigger=$trigger"
        )
        setAgpsStatus("Preparing file: $agpsName", AGPS_STATE_PENDING)

        thread(name = "update4g17k-agps-transfer") {
            var streamStarted = false
            try {
                Log.i(
                    TAG,
                    "$AGPS_LOG SDK request info type=$agpsType($agpsName) trigger=$trigger " +
                        "callbackUrl='${requestUrl.trim()}' " +
                        "cacheUrl='${BleCache.mAGpsFileUrl.orEmpty().trim()}'"
                )
                setAgpsStatus("Downloading file: $agpsName", AGPS_STATE_PENDING)

                val result = obtainAgpsFileFromSdkRequest(agpsType, agpsName, requestUrl)
                val file = result.file

                setAgpsStatus("Sending AGPS_FILE: $agpsName size=${file.length()} src=${result.source}", AGPS_STATE_RUNNING)

                val ok = if (agpsType == BleDeviceInfo.AGPS_EPO2) {
                    sendAGPSEPO2File(file)
                } else {
                    sendAgpsFile(file)
                }
                streamStarted = ok

                Log.i(
                    TAG,
                    "$AGPS_LOG file send requested ok=$ok key=${BleKey.AGPS_FILE} " +
                        "type=$agpsType($agpsName) trigger=$trigger source=${result.source} " +
                        "size=${file.length()} file=${file.absolutePath}"
                )

                if (ok) {
                    startAgpsStreamTimeout(agpsName = agpsName, trigger = trigger)
                    setAgpsStatus("Send requested: $agpsName size=${file.length()}", AGPS_STATE_RUNNING)
                } else {
                    cancelAgpsStreamTimeout()
                    setAgpsStatus("Send request failed: $agpsName", AGPS_STATE_FAILED)
                }
            } catch (e: Exception) {
                Log.e(TAG, "$AGPS_LOG file transfer failed", e)
                cancelAgpsStreamTimeout()
                setAgpsStatus("Failed: ${e.message}", AGPS_STATE_FAILED)
            } finally {
                if (!streamStarted) {
                    files.endAgps()
                }
            }
        }
    }

    private fun startAgpsStreamTimeout(
        agpsName: String,
        trigger: String
    ) {
        cancelAgpsStreamTimeout()

        val runnable = Runnable {
            if (!agpsTransferRunning) {
                return@Runnable
            }

            agpsStreamTimedOut = true
            files.endAgps()

            Log.w(
                TAG,
                "$AGPS_LOG stream timeout after ${AGPS_STREAM_TIMEOUT_MS}ms " +
                    "type=$agpsName trigger=$trigger; continue pending DB"
            )

            /*
             * Best-effort cancel only.
             * If the SDK exposes a stream cancel API, this attempts to call it
             * without creating a compile-time dependency on a specific SDK method.
             */
            cancelAgpsStreamBestEffort()

            setAgpsStatus(
                "Transfer timeout: ${AGPS_STREAM_TIMEOUT_MS / 1000}s; continue DB",
                AGPS_STATE_FAILED
            )
        }

        agpsStreamTimeoutRunnable = runnable
        mainHandler.postDelayed(runnable, AGPS_STREAM_TIMEOUT_MS)

        Log.i(
            TAG,
            "$AGPS_LOG stream timeout scheduled ${AGPS_STREAM_TIMEOUT_MS}ms " +
                "type=$agpsName trigger=$trigger"
        )
    }

    private fun cancelAgpsStreamTimeout() {
        agpsStreamTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        agpsStreamTimeoutRunnable = null
    }

    private fun cancelAgpsStreamBestEffort() {
        runCatching {
            if (BleConnector.isSendStream()) {
                BleConnector.stopStream()
                Log.i(TAG, "$AGPS_LOG SDK stream stopped")
            }
        }.onFailure {
            Log.w(TAG, "$AGPS_LOG SDK stream stop failed", it)
        }
    }

    private fun obtainAgpsFileFromSdkRequest(
        agpsType: Int,
        agpsName: String,
        requestUrl: String
    ): AgpsFileResult {
        val downloadUrl = resolveAgpsDownloadUrl(requestUrl)

        if (agpsType == BleDeviceInfo.AGPS_AGNSS) {
            val position = getAgpsPosition()
            val target = agpsCacheFile("agnss")

            return try {
                Log.i(
                    TAG,
                    "$AGPS_LOG SDK AGNSS socket selected " +
                        "lat=${position.latitude} lon=${position.longitude} " +
                        "alt=${position.altitude} source=${position.source}"
                )
                setAgpsStatus("Downloading AGNSS socket", AGPS_STATE_PENDING)
                downloadAgnssFileBySocket(position, target)
                AgpsFileResult(target, "agnss-socket/${position.source}")
            } catch (socketError: Exception) {
                if (downloadUrl.isNullOrBlank()) {
                    throw socketError
                }

                Log.w(
                    TAG,
                    "$AGPS_LOG AGNSS socket failed; fallback to SDK URL url='$downloadUrl'",
                    socketError
                )
                setAgpsStatus("AGNSS socket failed; URL fallback", AGPS_STATE_PENDING)
                downloadAgpsFile(downloadUrl, target)
                AgpsFileResult(target, "url-fallback")
            }
        }

        val target = agpsCacheFile(agpsCacheExtension(agpsType))
        if (!downloadUrl.isNullOrBlank()) {
            Log.i(TAG, "$AGPS_LOG SDK AGPS URL selected type=$agpsType($agpsName) url='$downloadUrl'")
            setAgpsStatus("Downloading file: $agpsName", AGPS_STATE_PENDING)
            downloadAgpsFile(downloadUrl, target)
            return AgpsFileResult(target, "url")
        }

        Log.w(TAG, "$AGPS_LOG SDK AGPS URL is empty type=$agpsType($agpsName)")
        throw IOException(
            "AGPS URL is empty for $agpsName. SDK did not provide requestUrl or BleCache.mAGpsFileUrl"
        )
    }

    private fun resolveAgpsDownloadUrl(requestUrl: String): String? {
        val fromRequest = requestUrl.trim()
        if (isHttpUrl(fromRequest)) {
            return fromRequest
        }

        val fromCache = BleCache.mAGpsFileUrl.orEmpty().trim()
        if (isHttpUrl(fromCache)) {
            return fromCache
        }

        return null
    }

    private fun isHttpUrl(value: String): Boolean {
        return value.startsWith("http://", ignoreCase = true) ||
            value.startsWith("https://", ignoreCase = true)
    }

    private fun agpsCacheFile(extension: String): File {
        val safeExtension = extension.trim().trimStart('.').ifBlank { "bin" }
        val dir = externalCacheDir ?: cacheDir
        return File(dir, "${AGPS_CACHE_FILE_PREFIX}_${System.currentTimeMillis()}.$safeExtension")
    }

    private fun agpsCacheExtension(agpsType: Int): String {
        return when (agpsType) {
            BleDeviceInfo.AGPS_EPO -> "dat"
            BleDeviceInfo.AGPS_UBLOX -> "alp"
            BleDeviceInfo.AGPS_AGNSS -> "bin"
            BleDeviceInfo.AGPS_EPO2 -> "dat"
            BleDeviceInfo.AGPS_LTO -> "brm"
            BleDeviceInfo.AGPS_6228 -> "pgl"
            BleDeviceInfo.AGPS_S10 -> "pgl"
            else -> "bin"
        }
    }

    private fun agpsTypeName(agpsType: Int): String {
        return when (agpsType) {
            BleDeviceInfo.AGPS_NONE -> "AGPS_NONE"
            BleDeviceInfo.AGPS_EPO -> "AGPS_EPO"
            BleDeviceInfo.AGPS_UBLOX -> "AGPS_UBLOX"
            BleDeviceInfo.AGPS_AGNSS -> "AGPS_AGNSS"
            BleDeviceInfo.AGPS_EPO2 -> "AGPS_EPO2"
            BleDeviceInfo.AGPS_LTO -> "AGPS_LTO"
            BleDeviceInfo.AGPS_6228 -> "AGPS_6228"
            BleDeviceInfo.AGPS_S10 -> "AGPS_S10"
            else -> "AGPS_UNKNOWN_$agpsType"
        }
    }

    private fun downloadAgpsFile(urlString: String, target: File) {
        var connection: HttpURLConnection? = null

        try {
            Log.i(TAG, "$AGPS_LOG HTTP download start url='$urlString'")

            connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = AGPS_DOWNLOAD_TIMEOUT_MS
                readTimeout = AGPS_DOWNLOAD_TIMEOUT_MS
                requestMethod = "GET"
                instanceFollowRedirects = true
            }

            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("AGPS HTTP error: $code")
            }

            val contentLength = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                connection.contentLengthLong
            } else {
                connection.contentLength.toLong()
            }
            if (contentLength > AGPS_MAX_FILE_BYTES) {
                throw IOException("AGPS file too large: $contentLength")
            }

            val size = BufferedInputStream(connection.inputStream).use { input ->
                copyInputStreamToFile(input, target)
            }

            Log.i(
                TAG,
                "$AGPS_LOG HTTP file downloaded size=$size url='$urlString' file=${target.absolutePath}"
            )
            setAgpsStatus("Downloaded file: size=$size", AGPS_STATE_PENDING)
        } finally {
            connection?.disconnect()
        }
    }

    private fun downloadAgnssFileBySocket(position: AgpsPosition, target: File) {
        val credentials = java.util.Properties()
        java.io.File(filesDir, "agnss.properties").inputStream().use { credentials.load(it) }
        fun field(key: String) = credentials.getProperty(key)?.takeIf { value ->
            value.isNotBlank() && value.none { it == ';' || it.isISOControl() }
        } ?: throw IOException("Missing or invalid AGNSS configuration")
        val user = field("user")
        val password = field("pwd")
        Log.i(
            TAG,
            "$AGPS_LOG AGNSS socket download start host=$AGPS_SOCKET_HOST port=$AGPS_SOCKET_PORT " +
                "lat=${position.latitude} lon=${position.longitude} alt=${position.altitude} " +
                "source=${position.source}"
        )

        Socket().use { socket ->
            socket.connect(
                InetSocketAddress(AGPS_SOCKET_HOST, AGPS_SOCKET_PORT),
                AGPS_SOCKET_TIMEOUT_MS
            )
            socket.soTimeout = AGPS_DOWNLOAD_TIMEOUT_MS

            val request = "user=$user;pwd=$password;" +
                "cmd=full;" +
                "lat=${position.latitude};" +
                "lon=${position.longitude};" +
                "alt=${position.altitude};"

            val output = socket.getOutputStream()
            output.write(request.toByteArray(Charsets.UTF_8))
            output.flush()

            val size = BufferedInputStream(socket.getInputStream()).use { input ->
                copyInputStreamToFile(input, target)
            }

            Log.i(
                TAG,
                "$AGPS_LOG AGNSS socket file downloaded size=$size " +
                    "file=${target.absolutePath} source=${position.source}"
            )
            setAgpsStatus("Downloaded AGNSS: size=$size", AGPS_STATE_PENDING)
        }
    }

    private fun sendAgpsFile(file: File): Boolean {
        if (!file.exists() || file.length() <= 0L) {
            throw IOException("AGPS file is empty")
        }

        Log.i(
            TAG,
            "$AGPS_LOG sendStream key=${BleKey.AGPS_FILE} size=${file.length()} path=${file.absolutePath}"
        )
        return BleConnector.sendStream(BleKey.AGPS_FILE, file)
    }

    private fun sendAGPSEPO2File(file: File): Boolean {
        val source = file.readBytes()
        val gpsBlockSize = 32 * 72
        val gnsBlockSize = 24 * 72
        val lineLength = gpsBlockSize + gnsBlockSize
        val satelliteCount = 12
        val expectedLength = lineLength * satelliteCount

        if (source.size < expectedLength) {
            throw IOException("AGPS_EPO2 file too small: ${source.size}, expected=$expectedLength")
        }

        val finalBytes = ByteArray(expectedLength)
        val gpsLength = gpsBlockSize * satelliteCount
        var gpsOffset = 0
        var gnsOffset = gpsLength

        for (satellite in 0 until satelliteCount) {
            val base = satellite * lineLength

            System.arraycopy(source, base, finalBytes, gpsOffset, gpsBlockSize)
            gpsOffset += gpsBlockSize

            System.arraycopy(source, base + gpsBlockSize, finalBytes, gnsOffset, gnsBlockSize)
            gnsOffset += gnsBlockSize
        }

        Log.i(TAG, "$AGPS_LOG sendStream key=${BleKey.AGPS_FILE} EPO2 rearranged size=${finalBytes.size}")
        return BleConnector.sendStream(BleKey.AGPS_FILE, finalBytes)
    }

    private fun copyInputStreamToFile(input: InputStream, target: File): Long {
        target.parentFile?.mkdirs()
        if (target.exists() && !target.delete()) {
            throw IOException("AGPS cache file delete failed: ${target.absolutePath}")
        }

        var total = 0L
        val buffer = ByteArray(16 * 1024)

        BufferedOutputStream(FileOutputStream(target)).use { output ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue

                total += read.toLong()
                if (total > AGPS_MAX_FILE_BYTES) {
                    throw IOException("AGPS file too large: $total")
                }

                output.write(buffer, 0, read)
            }
            output.flush()
        }

        if (total <= 0L) {
            throw IOException("AGPS file is empty")
        }

        return total
    }

    @SuppressLint("MissingPermission")
    private fun getAgpsPosition(): AgpsPosition {
        if (hasLocationPermission()) {
            val locationManager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            val location = locationManager?.let { manager ->
                listOf(
                    LocationManager.GPS_PROVIDER,
                    LocationManager.NETWORK_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER
                ).mapNotNull { provider ->
                    runCatching {
                        manager.getLastKnownLocation(provider)
                    }.getOrNull()
                }.maxByOrNull { it.time }
            }

            if (location != null) {
                return location.toAgpsPosition("last-known")
            }
        } else {
            Log.w(TAG, "$AGPS_LOG location permission is missing; zero coordinate fallback will be used")
            setAgpsStatus("Location missing; zero fallback", AGPS_STATE_PENDING)
        }

        Log.d(TAG, "$AGPS_LOG location unavailable; using zero coordinate fallback")
        return AgpsPosition(
            latitude = 0.0,
            longitude = 0.0,
            altitude = 0,
            source = "zero-fallback"
        )
    }

    private fun Location.toAgpsPosition(source: String): AgpsPosition {
        return AgpsPosition(
            latitude = latitude,
            longitude = longitude,
            altitude = if (hasAltitude()) altitude.toInt() else 0,
            source = source
        )
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
    }

    private fun setAgpsStatus(
        text: String,
        state: String? = null
    ) {
        Log.d(TAG, "$AGPS_LOG service status: $text")
        state?.let { agpsTransferState = it }
        broadcastStatus(
            agps = text,
            agpsState = state ?: agpsTransferState
        )
    }

    private fun broadcastCurrentStatus() {
        val ble = when {
            sessionConnected || bleConnected -> BLE_DISPLAY_CONNECTED
            else -> BLE_DISPLAY_DISCONNECTED
        }
        broadcastStatus(
            ble = ble,
            agps = when {
                sessionConnected -> "Session connected"
                connectionDesired -> "Automatic reconnect active: ${displayTargetDevice()}"
                else -> null
            },
            agpsState = agpsTransferState
        )
    }

    private fun broadcastStatus(
        ble: String? = null,
        agps: String? = null,
        agpsState: String? = null
    ) {
        sendBroadcast(
            Intent(ACTION_AGPS_STATUS).apply {
                setPackage(packageName)
                putExtra(EXTRA_BLE_CONNECTED, bleConnected)
                putExtra(EXTRA_SESSION_CONNECTED, sessionConnected)
                putExtra(EXTRA_CONNECTION_DESIRED, connectionDesired)
                putExtra(EXTRA_DEVICE_ADDRESS, targetDeviceAddress)
                putExtra(EXTRA_DEVICE_NAME, targetDeviceName)
                ble?.let { putExtra(EXTRA_BLE_STATUS, it) }
                agpsState?.let { putExtra(EXTRA_AGPS_TRANSFER_STATE, it) }
                agps?.let {
                    putExtra(EXTRA_AGPS_STATUS, it)
                    putExtra(EXTRA_STATUS, it)
                }
            }
        )

        if (!serviceDestroying) {
            mainHandler.post {
                if (serviceDestroying) return@post
                runCatching {
                    startConnectedDeviceForeground(buildForegroundStatusText())
                }.onFailure {
                    Log.w(TAG, "Foreground notification refresh failed", it)
                }
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.ble_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Maintains BLE connection, and AGPS transfer"
        }

        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(status: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(getString(R.string.ble_active_title))
                .setContentText(status)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(getString(R.string.ble_active_title))
                .setContentText(status)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .setPriority(Notification.PRIORITY_LOW)
                .build()
        }
    }


    private data class AgpsPosition(
        val latitude: Double,
        val longitude: Double,
        val altitude: Int,
        val source: String
    )

    private data class AgpsFileResult(
        val file: File,
        val source: String
    )
}
