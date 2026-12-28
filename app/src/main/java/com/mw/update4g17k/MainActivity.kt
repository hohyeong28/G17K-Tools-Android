package com.mw.update4g17k

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.provider.DocumentsContract
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.bestmafen.baseble.scanner.AbsBleScanner
import com.bestmafen.baseble.scanner.BleDevice
import com.bestmafen.baseble.scanner.BleScanCallback
import com.bestmafen.baseble.scanner.ScannerFactory
import com.szabh.smable3.component.BleConnector
import com.szabh.smable3.component.BleHandleCallback
import com.szabh.smable3.entity.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : android.app.Activity() {

    companion object {
        private const val REQUEST_BNT_ROOT = 1009
        private const val ROOT_DECLINED = "bnt_root_declined"
        private const val REQUEST_QR = 1008
        private const val REQUEST_PHOTO = 1007
        private const val REQUEST_MUSIC = 1006
        private const val REQUEST_CLUBS = 1005
        private const val REQUEST_SERVER = 1003
        private const val REQUEST_FIRMWARE = 1004
        private const val TAG = "Updater"
        private const val BLE_DISPLAY_CONNECTED = "CONNECTED"
        private const val BLE_DISPLAY_DISCONNECTED = "DIS-CONNECTED"
        private const val MAX_LOG_LINES = 300
        private const val REQUEST_CODE_RUNTIME_PERMISSIONS = 1001
        private const val REQUEST_CODE_POST_NOTIFICATIONS = 1002
    }

    private val devices = mutableListOf<BleDevice>()
    private val deviceTexts = mutableListOf<String>()
    private lateinit var deviceAdapter: ArrayAdapter<String>

    private lateinit var bleStatusText: TextView
    private lateinit var deviceList: ListView
    private lateinit var logScrollView: ScrollView
    private lateinit var logTextView: TextView

    private val transferLogLines = mutableListOf<String>()
    private val weatherLog: (String, Long) -> Unit = { message, at ->
        appendLog("기상청 · $message", at, weather = true)
    }
    private var UpdaterServiceReceiverRegistered = false
    private var UpdaterServiceStartRequested = false
    private var bleUiConnected = false
    private var bleConnectInProgress = false

    private val UpdaterServiceStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != UpdaterBleService.ACTION_AGPS_STATUS) return

            val ble = intent.getStringExtra(UpdaterBleService.EXTRA_BLE_STATUS)
            qrAgpsBusy = intent.getStringExtra(UpdaterBleService.EXTRA_AGPS_TRANSFER_STATE) in
                listOf(UpdaterBleService.AGPS_STATE_PENDING, UpdaterBleService.AGPS_STATE_RUNNING)
            refreshQr()
            val agps = intent.getStringExtra(UpdaterBleService.EXTRA_AGPS_STATUS)
            val bleConnected = intent.getBooleanExtra(
                UpdaterBleService.EXTRA_BLE_CONNECTED,
                false
            )
            val sessionConnected = intent.getBooleanExtra(
                UpdaterBleService.EXTRA_SESSION_CONNECTED,
                false
            )
            val connectionDesired = intent.getBooleanExtra(
                UpdaterBleService.EXTRA_CONNECTION_DESIRED,
                false
            )
            val deviceName = intent.getStringExtra(UpdaterBleService.EXTRA_DEVICE_NAME)
            val deviceAddress = intent.getStringExtra(UpdaterBleService.EXTRA_DEVICE_ADDRESS)

            if (!ble.isNullOrBlank()) {
                when {
                    bleConnected || sessionConnected -> {
                        setBleStatusConnected()
                        appendLog("SERVICE BLE: $ble")
                    }

                    connectionDesired -> {
                        val target = listOfNotNull(deviceName, deviceAddress)
                            .filter { it.isNotBlank() }
                            .joinToString(" / ")
                        setBleStatusReconnecting(
                            if (target.isBlank()) "Automatic reconnect active" else "Reconnecting: $target"
                        )
                    }

                    else -> setBleStatusDisconnected("SERVICE BLE: $ble")
                }
            }

            if (!agps.isNullOrBlank()) {
                setAgpsStatus(agps)
            }

        }
    }

    private val scanner: AbsBleScanner by lazy {
        ScannerFactory.newInstance()
            .setScanDuration(12)
            .setBleScanCallback(object : BleScanCallback {

                override fun onBluetoothDisabled() {
                    setBleStatusDisconnected("Bluetooth is disabled")
                }

                override fun onScan(scan: Boolean) {
                    if (scan) {
                        if (!sessionReady()) setBleStatus("Scanning...")
                    } else {
                        if (!bleUiConnected && !bleConnectInProgress) {
                            setBleStatusDisconnected("Scan stopped")
                        } else {
                            appendLog("BLE: Scan stopped")
                        }
                    }
                }

                override fun onDeviceFound(device: BleDevice) {
                    val address = getDeviceAddress(device) ?: return
                    val name = getDeviceName(device)
                    if (!isFitmadeY(name)) return

                    runOnUiThread {
                        val existingIndex = devices.indexOfFirst {
                            getDeviceAddress(it) == address
                        }
                        val isNewDevice = existingIndex < 0

                        if (isNewDevice) {

                            devices.add(device)
                        } else {
                            devices[existingIndex] = device
                        }

                        sortScannedDevicesByRssi()

                        if (isNewDevice) {
                            appendLog(
                                "BLE device found: $name / $address RSSI:${device.mRssi}"
                            )
                        }
                    }
                }
            })
    }

    private val callback = object : BleHandleCallback {

        override fun onDeviceConnected(device: BluetoothDevice) {
            appendLog("BLE connected device: ${device.address}")
            setBleStatusConnected()
        }

        override fun onSessionStateChange(status: Boolean) {
            if (status) {
                setBleStatusConnected()
            } else {
                setBleStatusDisconnected("Session disconnected")
            }
        }

        override fun onIdentityCreate(status: Boolean, deviceInfo: BleDeviceInfo?) {
            appendLog(if (status) "BLE identity created" else "BLE identity failed")
            if (!status) {
                setBleStatusDisconnected("Identity failed")
            }
        }

    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Log.d(TAG, "MainActivity onCreate")

        rootChecked = savedInstanceState?.getBoolean("rootChecked") == true
        buildUi()
        savedInstanceState?.getBundle("alertDialog")?.let { showAlertSettings(it) }
        savedInstanceState?.getBundle("faceEditor")?.let { showWatchFace(it) }
        appendLog("Application started")

        BleConnector.addHandleCallback(callback)
        Log.d(TAG, "BleHandleCallback registered")
        appendLog("BLE callback registered")

        registerUpdaterServiceReceiver()

        val requiredPermissionsReady = ensurePermissions()
        if (requiredPermissionsReady) {
            startAndQueryUpdaterBleService()
            requestPostNotificationPermissionIfNeeded()
        }

    }

    override fun onPause() {
        WeatherSync.foreground(null)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        WeatherSync.foreground(weatherLog)
        alertDialog?.refreshPermissions()
        dbStatus.removeCallbacks(otaDisplay)
        otaDisplay.run()

        if (hasRequiredRuntimePermissions()) {
            queryUpdaterBleServiceStatus()
        }
    }

    override fun onDestroy() {
        settingsUi?.close()
        faceHistoryDialog?.dismiss()
        faceEditor?.dismiss()
        alertDialog?.dismiss()
        dbStatus.removeCallbacks(otaDisplay)
        closeProgress()
        dbDialog?.dismiss()
        recheckDialog?.dismiss()
        dbWorker?.interrupt()
        unregisterUpdaterServiceReceiver()
        BleConnector.removeHandleCallback(callback)
        scanner.exit()
        super.onDestroy()
    }

    private var alertDialog: NotificationSettingsDialog? = null
    private var settingsUi: WatchSettingsUi? = null

    private fun showWatchSettings() {
        if (!watchReady()) return
        if (qrBusy()) {
            dbNotice("워치 전송이 완료된 후 다시 시도하세요.")
            return
        }
        val address = currentFaceAddress() ?: return
        val connection = SettingsBridge.forWatch(address)
        if (connection == null) {
            dbNotice(preparingHint)
            return
        }
        settingsUi?.close()
        settingsUi = WatchSettingsUi(this, address, connection) { appendLog(it) }.also { it.show() }
    }

    private fun showAlertSettings(draft: Bundle? = null) {
        if (alertDialog != null) return
        alertDialog = NotificationSettingsDialog(this, draft) { alertDialog = null }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("rootChecked", rootChecked)
        faceEditor?.let { outState.putBundle("faceEditor", it.draft()) }
        alertDialog?.let { outState.putBundle("alertDialog", it.draft()) }
    }

    private lateinit var firmwareButton: Button
    private lateinit var faceButton: Button
    private lateinit var musicButton: Button
    private lateinit var clubButton: Button
    private lateinit var dbButton: Button
    private lateinit var dbStatus: TextView
    private var dbWorker: Thread? = null
    private val folderPrefs by lazy { getSharedPreferences("bntdb", MODE_PRIVATE) }

    private var rootChecked = false

    // Only the foreground activity may open the picker. Do not stack it on a
    // runtime permission dialog or reopen it after rotation or cancellation.
    private fun checkStartupRoot() {
        if (rootChecked || isFinishing || isDestroyed || dbWorker != null ||
            FirmwareOta.state != null || MusicTransfer.state != null || FaceTransfer.state != null) return
        val prompt = shouldRequestRoot(savedBntRoot() != null,
            folderPrefs.getBoolean(ROOT_DECLINED, false), rootChecked)
        rootChecked = true
        if (prompt) chooseTree(REQUEST_BNT_ROOT)
    }

    private fun chooseTree(request: Int = REQUEST_SERVER) {
        rootChecked = true
        showDb("내장 저장공간에서 $BNT_PATH 폴더를 선택하세요. DB, 펌웨어, 날씨에 함께 사용됩니다.")
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            if (Build.VERSION.SDK_INT >= 26) {
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(
                    STORAGE_PROVIDER, BNT_ROOT_ID))
            }
        }
        try {
            startActivityForResult(picker, request)
        } catch (e: android.content.ActivityNotFoundException) {
            showDb("시스템 폴더 선택기를 찾을 수 없습니다.")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == WatchSettingsUi.PICK) {
            settingsUi?.contactResult(if (resultCode == RESULT_OK) data?.data else null)
            return
        }
        if (requestCode == REQUEST_QR) {
            if (resultCode == RESULT_OK) data?.getStringExtra("mac")?.let { address ->
                if (!hasRequiredRuntimePermissions() || qrBusy()) {
                    Toast.makeText(this, "권한과 전송 상태를 확인한 후 다시 시도하세요.", Toast.LENGTH_LONG).show()
                } else if (sessionReady() && BleConnector.mBluetoothGatt?.device?.address == address) {
                    setBleStatusConnected()
                    Toast.makeText(this, "이미 연결된 워치입니다.", Toast.LENGTH_SHORT).show()
                } else if (android.bluetooth.BluetoothAdapter.checkBluetoothAddress(address)) {
                    appendLog("QR BLE: FITMADE-Y / $address")
                    connectAddress(address, "FITMADE-Y", fromQr = true)
                }
            }
            return
        }
        if (requestCode == REQUEST_PHOTO) {
            if (resultCode == RESULT_OK) data?.data?.let { faceEditor?.load(it) }
            return
        }
        if (requestCode == REQUEST_MUSIC) {
            if (resultCode == RESULT_OK && data != null) confirmMusic(data)
            return
        }
        if (requestCode !in listOf(REQUEST_BNT_ROOT, REQUEST_SERVER, REQUEST_FIRMWARE, REQUEST_CLUBS)) return
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            folderPrefs.edit().putBoolean(ROOT_DECLINED, true).apply()
            showDb("폴더 선택 취소 · DB 또는 펌웨어 업데이트에서 BnTDB를 선택할 수 있습니다.")
            return
        }
        updateJob("BnTDB 폴더 접근 권한 확인 중…") {
            contentResolver.validateBntRoot(uri)
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            check(contentResolver.persistedUriPermissions.any { it.isReadPermission && it.uri == uri }) {
                "폴더 읽기 권한을 저장하지 못했습니다. 내장 저장공간의 BnTDB 폴더를 선택하세요."
            }
            folderPrefs.edit().putString("bnt_root_uri", uri.toString()).remove(ROOT_DECLINED).apply()
            return@updateJob {
                WeatherSync.accessChanged()
                when (requestCode) {
                    REQUEST_BNT_ROOT -> showDb("BnTDB 폴더 읽기 권한 저장 완료")
                    REQUEST_FIRMWARE -> requestFirmware()
                    REQUEST_CLUBS -> requestClubs()
                    else -> compareDb(uri)
                }
            }
        }
    }

    private fun showMusicMenu() {
        dbDialog = android.app.AlertDialog.Builder(this)
            .setTitle("음악 관리")
            .setItems(arrayOf("음악 다운로드", "워치 음악 삭제")) { _, index ->
                if (index == 0) chooseMusic() else manageMusic()
            }
            .setNegativeButton("닫기", null).show()
    }

    private fun manageMusic(expected: String? = null, selection: List<String> = emptyList()) {
        if (!watchReady()) return
        val device = BleConnector.mBluetoothGatt?.device?.address ?: return
        if (expected != null && expected != device) {
            dbNotice("연결된 워치가 변경되었습니다. 곡 목록을 다시 조회하세요.")
            return
        }
        if (folderPrefs.contains("pending:$device")) {
            dbNotice("DB 업데이트 결과가 대기 중입니다. DB 업데이트에서 먼저 확인하세요.")
            return
        }
        if (dbWorker != null || FirmwareOta.state != null || MusicTransfer.state != null || FaceTransfer.state != null) return
        scanner.scan(false)
        MusicTransfer.manage(device, selection)
        otaDisplay.run()
    }

    private fun showWatchMusic(library: WatchMusic, title: String) {
        val names = library.names
        val builder = android.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setNegativeButton("닫기", null)
            .setNeutralButton("새로고침") { _, _ -> manageMusic() }
        if (names.isEmpty()) {
            dbDialog = builder.setMessage("워치의 /music/ 폴더에 삭제할 수 있는 MP3가 없습니다.").show()
            return
        }
        val checked = BooleanArray(names.size)
        val dialog = builder.setMultiChoiceItems(names.toTypedArray(), checked) { dlg, index, selected ->
            checked[index] = selected
            val count = checked.count { it }
            (dlg as android.app.AlertDialog).getButton(android.app.AlertDialog.BUTTON_POSITIVE).apply {
                text = if (count == 0) "선택 삭제" else "${count}곡 삭제"
                isEnabled = count > 0
            }
        }.setPositiveButton("선택 삭제") { _, _ ->
            val selected = names.filterIndexed { index, _ -> checked[index] }
            if (selected.isNotEmpty()) confirmMusicDeletion(library.address, selected)
        }.show()
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled = false
        dbDialog = dialog
    }

    private fun confirmMusicDeletion(device: String, selected: List<String>) {
        val names = selected.joinToString("\n")
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("워치에서 ${selected.size}곡을 삭제할까요?")
            .setMessage("워치 $device\n\n워치에서 재생을 멈추고 음악 화면을 닫아 주세요.\n" +
                "삭제한 곡은 복구할 수 없습니다. 휴대폰의 원본은 유지됩니다.\n\n$names")
            .setNegativeButton("취소", null)
            .setPositiveButton("삭제") { _, _ -> manageMusic(device, selected) }
            .show()
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setTextColor(Color.rgb(180, 30, 30))
        dbDialog = dialog
    }

    private fun chooseMusic() {
        if (!watchReady()) return
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/mpeg", "audio/mp3", "audio/x-mp3"))
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivityForResult(picker, REQUEST_MUSIC)
        } catch (_: android.content.ActivityNotFoundException) {
            dbNotice("MP3를 선택할 수 있는 파일 앱이 없습니다.")
        }
    }

    private fun confirmMusic(data: Intent) {
        val uris = mutableListOf<Uri>()
        data.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris.add(it) }
        }
        data.data?.let { uris.add(it) }
        if (uris.isEmpty() || !watchReady()) return
        updateJob("음악 파일 확인 중…") {
            val tracks = try {
                contentResolver.songs(uris)
            } catch (e: SecurityException) {
                error("선택한 음악 파일을 읽을 수 없습니다. 다시 선택하세요.")
            }
            val device = UpdaterBleService.withWatch { address, io ->
                check(!folderPrefs.contains("pending:$address")) {
                    "DB 업데이트 결과가 대기 중입니다. DB 업데이트에서 먼저 확인하세요."
                }
                io.requireUpdatePower()
                address
            }
            val total = tracks.sumOf { it.size.toLong() }
            val size = String.format(Locale.KOREA, "%.1f MiB", total / 1048576.0)
            val titles = tracks.joinToString("\n") { it.name }
            return@updateJob {
                dbDialog = android.app.AlertDialog.Builder(this)
                    .setTitle("음악 다운로드 · ${tracks.size}곡")
                    .setMessage("워치 $device\n/music/  ·  $size\n\n$titles\n\n" +
                        "같은 이름의 곡은 교체됩니다. 워치에서 음악 재생을 멈춰 주세요. " +
                        "곡마다 저장 경로와 크기, 마지막 512바이트를 확인합니다.")
                    .setNegativeButton("취소", null)
                    .setPositiveButton("워치로 전송") { _, _ ->
                        if (watchReady() && dbWorker == null && FirmwareOta.state == null &&
                            MusicTransfer.state == null && FaceTransfer.state == null) {
                            scanner.scan(false)
                            MusicTransfer.start(applicationContext.contentResolver, device, tracks)
                            otaDisplay.run()
                        }
                    }.show()
            }
        }
    }

    private fun showDb(message: String) {
        dbStatus.setPadding(0, dp(8), 0, dp(8))
        dbStatus.text = message
        appendLog("DB: $message")
    }

    private var dbDialog: android.app.Dialog? = null
    private fun requestDb() {
        if (!watchReady()) return
        val uri = savedBntRoot()
        if (uri != null) {
            compareDb(uri)
        } else {
            checkPower { chooseTree() }
        }
    }

    private fun sessionReady() = BleConnector.isAvailable() && BleConnector.mBluetoothGatt != null

    private val connectionHint = "먼저 워치를 연결하세요."
    private val preparingHint = "워치 통신 준비 중입니다. 연결 완료 후 다시 시도하세요."

    private fun watchReady(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
            dbNotice("블루투스 연결 권한이 필요합니다.")
            return false
        }
        if (!sessionReady()) {
            if (bleConnectInProgress || bleUiConnected) {
                setBleStatusReconnecting("CONNECTING")
                showDb(preparingHint)
            } else {
                showDb(connectionHint)
            }
            return false
        }
        return true
    }

    private var progressDialog: android.app.AlertDialog? = null
    private lateinit var updateBar: android.widget.ProgressBar
    private val percentPattern = Regex("""\b([0-9]{1,3})%""")

    private fun closeProgress() {
        progressDialog?.dismiss()
        progressDialog = null
    }

    private fun showProgress(message: String) {
        if (isDestroyed || isFinishing) return
        if (progressDialog == null) {
            updateBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                setPadding(dp(24), dp(12), dp(24), dp(24))
            }
            progressDialog = android.app.AlertDialog.Builder(this)
                .setTitle(when {
                    FaceTransfer.state != null -> "나만의 워치 페이스"
                    MusicTransfer.state != null -> "음악 관리"
                    else -> "업데이트 진행 상황"
                })
                .setMessage(message)
                .setView(updateBar)
                .setCancelable(false)
                .show()
            progressDialog?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        progressDialog?.setMessage(message)
        val percent = percentPattern.find(message.substringBefore('\n'))?.groupValues?.get(1)?.toInt()
        updateBar.isIndeterminate = percent == null
        if (percent != null) updateBar.progress = percent
    }

    private fun updateJob(message: String, job: () -> (() -> Unit)) {
        if (dbWorker != null || FirmwareOta.state != null || MusicTransfer.state != null || FaceTransfer.state != null) return
        dbStatus.keepScreenOn = true
        firmwareButton.isEnabled = false
        clubButton.isEnabled = false
        qrButton.isEnabled = false
        faceButton.isEnabled = false
        musicButton.isEnabled = false
        dbButton.isEnabled = false
        showProgress(message)
        dbWorker = kotlin.concurrent.thread(name = "bntdb-worker") {
            val finish: () -> Unit = try {
                job()
            } catch (_: InterruptedException) {
                return@thread
            } catch (e: Exception) {
                Log.e(TAG, "DB operation failed", e)
                val reason = if (e is SecurityException && !BleConnector.isAvailable())
                    "블루투스 연결 권한을 확인하세요."
                else if (e is SecurityException) "BnTDB 폴더 읽기 권한을 확인하세요."
                else e.message ?: e.javaClass.simpleName
                val failure: () -> Unit = { dbNotice(reason) }
                failure
            }
            runOnUiThread {
                if (!isDestroyed && !isFinishing) {
                    closeProgress()
                    dbStatus.keepScreenOn = false
                    dbWorker = null
                    refreshQr()
                    firmwareButton.isEnabled = true
                    clubButton.isEnabled = true
                    faceButton.isEnabled = true
                    musicButton.isEnabled = true
                    dbButton.isEnabled = true
                    finish()
                }
            }
        }
    }

    private fun dbNotice(message: String) {
        showDb(message)
        dbDialog = android.app.AlertDialog.Builder(this).setMessage(message)
            .setPositiveButton("확인", null).show()
    }

    private fun dbProgress(message: String) = runOnUiThread {
        if (dbWorker != null) showProgress(message)
    }

    private fun transfer(device: String, io: DbIo) = DbTransfer(io, ::dbProgress, { pending ->
        val key = "pending:$device"
        val editor = folderPrefs.edit()
        if (pending == null) editor.remove(key)
        else editor.putString(key, com.google.gson.Gson().toJson(pending))
        check(editor.commit()) { "워치 적용 요청 저장 실패" }
    })

    private fun checkPower(onReady: (Int) -> Unit) {
        if (!watchReady()) return
        updateJob("워치 배터리 확인 중…") {
            val percent = UpdaterBleService.withWatch { _, io -> io.requireUpdatePower() }
            return@updateJob { onReady(percent) }
        }
    }

    private fun warning(percent: Int) =
        "워치 배터리  $percent%\n\n통신 장애를 방지하기 위해 스마트폰과 워치를 가까이 두세요.\n" +
            "업데이트 중에는 워치 전원을 끄거나 BLE 연결을 해제하지 마세요."

    private fun phoneFirmware(firmwareTree: Uri, watch: FirmwareVersion): OtaPackage {
        val firmwareId = contentResolver.bntDirectory(firmwareTree, "FIRMWARE")
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(firmwareTree, firmwareId)
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        val files = mutableListOf<Triple<String, Long, Uri>>()
        val cursor = contentResolver.query(children, columns, null, null, null)
            ?: error("FIRMWARE 폴더를 읽을 수 없습니다.")
        cursor.use {
            while (it.moveToNext()) {
                if (it.getString(2) != DocumentsContract.Document.MIME_TYPE_DIR)
                    files.add(Triple(it.getString(0), it.getLong(1),
                        DocumentsContract.buildDocumentUriUsingTree(firmwareTree, it.getString(3))))
            }
        }
        val (firmwareName, uiName) = selectOtaFiles(files.map { it.first to it.second }, watch)
        val firmware = firmwareName.let { selected ->
            val (name, size, uri) = files.single { it.first == selected }
            OtaFile(name, size, checkNotNull(firmwareFileVersion(name)), uri)
        }
        val ui = uiName?.let {
            val (name, size, uri) = files.single { it.first == uiName }
            val header = ByteArray(80)
            contentResolver.openInputStream(uri)?.use { java.io.DataInputStream(it).readFully(header) }
                ?: error("UI 파일을 열 수 없습니다.")
            OtaFile(name, size, uiHeader(header, size), uri)
        }
        return OtaPackage(firmware, ui)
    }

    private lateinit var scanButton: Button
    private lateinit var disconnectButton: Button
    private var recheckDialog: android.app.AlertDialog? = null

    private fun offerFirmwareRecheck(result: FirmwareOta.State) {
        if (recheckDialog?.isShowing == true) return
        showDb(result.message)
        recheckDialog = android.app.AlertDialog.Builder(this)
            .setTitle("펌웨어 업데이트 확인")
            .setMessage(result.message)
            .setPositiveButton("수동 재확인") { _, _ ->
                FirmwareOta.recheck(result)
                dbStatus.removeCallbacks(otaDisplay)
                otaDisplay.run()
            }
            .setNegativeButton("취소") { _, _ -> FirmwareOta.consume(result) }
            .setCancelable(false)
            .show()
    }

    private val otaDisplay = object : Runnable {
        override fun run() {
            if (isDestroyed || isFinishing) return
            val music = MusicTransfer.state
            val face = FaceTransfer.state
            val current = face ?: music ?: FirmwareOta.state ?: return
            val idle = !current.running
            scanButton.isEnabled = idle
            refreshQr()
            disconnectButton.isEnabled = idle
            deviceList.isEnabled = idle
            firmwareButton.isEnabled = idle
            clubButton.isEnabled = idle
            faceButton.isEnabled = idle
            musicButton.isEnabled = idle
            dbButton.isEnabled = idle
            dbStatus.keepScreenOn = !idle
            if (idle) {
                closeProgress()
                if (current.recheck != null) {
                    offerFirmwareRecheck(current)
                    return
                }
                when {
                    face != null -> FaceTransfer.consume(face)
                    music != null -> {
                        val library = MusicTransfer.consume(music)
                        if (library != null) {
                            appendLog("음악 · ${current.message}")
                            showWatchMusic(library, current.message)
                            return
                        }
                    }
                    else -> FirmwareOta.consume(current)
                }
                dbNotice(current.message)
            } else {
                showProgress(current.message + "\n\n스마트폰과 워치를 가까이 두세요.\n워치 전원을 끄거나 BLE 연결을 해제하지 마세요.")
                dbStatus.postDelayed(this, 200)
            }
        }
    }

    private val history by lazy { FaceHistory(java.io.File(filesDir, "face-history")) }
    private var faceHistoryDialog: FaceHistoryDialog? = null
    private fun currentFaceAddress() = runCatching { BleConnector.mBluetoothGatt?.device?.address }.getOrNull()

    private fun showFaceHistory() {
        if (faceHistoryDialog != null || faceEditor != null) return
        val address = currentFaceAddress()?.takeIf { sessionReady() }
        faceHistoryDialog = FaceHistoryDialog(this, history, address, { showWatchFace() },
            { face, photo -> sendDesign(address, photo, face.style, face) },
            { faceHistoryDialog = null })
    }

    private fun sendDesign(address: String?, photo: android.graphics.Bitmap?, style: FaceStyle, saved: SavedFace?): Boolean {
        if (!watchReady() || address == null || address != currentFaceAddress()) {
            Toast.makeText(this, "워치를 연결한 후 다시 열어 주세요.", Toast.LENGTH_LONG).show()
            return false
        }
        if (dbWorker != null || FirmwareOta.state != null || MusicTransfer.state != null || FaceTransfer.state != null) {
            Toast.makeText(this, "다른 전송이 끝난 후 다시 시도하세요.", Toast.LENGTH_LONG).show()
            return false
        }
        scanner.scan(false)
        FaceTransfer.start(address, photo, style, history, saved)
        otaDisplay.run()
        return true
    }

    private var faceEditor: FaceEditor? = null

    private fun showWatchFace(draft: Bundle? = null) {
        if (faceEditor != null) return
        val address = if (draft != null) draft.getString("address") else currentFaceAddress()
        faceEditor = FaceEditor(this, address, draft, pick = {
            try {
                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivityForResult(intent, REQUEST_PHOTO)
            } catch (_: android.content.ActivityNotFoundException) {
                Toast.makeText(this, "사진을 선택할 앱이 없습니다.", Toast.LENGTH_LONG).show()
            }
        }, send = { photo, style -> sendDesign(address, photo, style, null)
        }, closed = { faceEditor = null })
        draft?.getString("photo")?.let { faceEditor?.load(Uri.parse(it), draft.getFloatArray("crop")) }
    }
    private fun requestFirmware() {
        if (!watchReady()) return
        val firmwareTree = savedBntRoot()
        if (firmwareTree == null) {
            chooseTree(REQUEST_FIRMWARE)
            return
        }
        updateJob("워치 펌웨어 버전과 배터리 확인 중…") {
            val (device, watch, percent) = UpdaterBleService.withWatch { address, io ->
                Triple(address, FirmwareVersion.parse(io.firmwareVersion()), io.batteryPercent())
            }
            val file = try {
                phoneFirmware(firmwareTree, watch)
            } catch (e: Exception) {
                return@updateJob { dbNotice(firmwareSummary(watch, percent) + "\n\n" +
                    (e.message ?: "FIRMWARE 폴더를 확인하세요.")) }
            }
            val steps = file.plan(watch)
            val summary = firmwareSummary(watch, percent, file.firmware.version)
            return@updateJob {
                when {
                    steps.isEmpty() -> dbNotice(summary)
                    percent <= 50 -> dbNotice("$summary\n\n배터리가 50% 이하이면 업데이트할 수 없습니다.\n51% 이상 충전한 후 다시 시도하세요.")
                    else -> {
                        showDb(summary)
                        val title = if (OtaKind.UI in steps) "UI → 펌웨어 업데이트" else "펌웨어 업데이트"
                        val dialog = android.app.AlertDialog.Builder(this)
                            .setTitle(title)
                            .setMessage("$summary\n\n업데이트 후 워치가 재부팅됩니다.\n\n" +
                                "스마트폰과 워치를 가까이 두세요.\n워치 전원을 끄거나 BLE 연결을 해제하지 마세요.")
                            .setNegativeButton("취소", null)
                            .setPositiveButton("업데이트 진행") { _, _ -> startOta(device, watch, file) }
                            .show()
                        dbDialog = dialog
                        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).apply {
                            val fill = android.graphics.drawable.GradientDrawable().apply {
                                cornerRadius = dp(8).toFloat()
                                setColor(Color.rgb(0, 91, 181))
                            }
                            background = android.graphics.drawable.RippleDrawable(
                                android.content.res.ColorStateList.valueOf(0x33FFFFFF), fill, null)
                            setTextColor(Color.WHITE)
                            typeface = Typeface.DEFAULT_BOLD
                            setPadding(dp(16), dp(8), dp(16), dp(8))
                            minimumHeight = dp(48)
                        }
                    }
                }
            }
        }
    }

    private fun startOta(device: String, watch: FirmwareVersion, files: OtaPackage) {
        if (!watchReady() || FirmwareOta.state != null || MusicTransfer.state != null || FaceTransfer.state != null) return
        scanner.scan(false)
        FirmwareOta.start(applicationContext.contentResolver, device, watch, files)
        otaDisplay.run()
    }

    private fun requestClubs(prompt: Boolean = true) {
        if (!watchReady()) return
        val uri = savedBntRoot()
        if (uri == null) {
            chooseTree(REQUEST_CLUBS)
            return
        }
        updateJob("워치와 스마트폰 DB 릴리즈 확인 중…") {
            val watch = UpdaterBleService.withWatch { device, io ->
                transfer(device, io).installedRelease()
            }
            val reader = BntReader(ServerTree(contentResolver, uri)::open)
            val directory = ClubDirectory(reader.metadata().db)
            val phone = directory.release
            val showList = { dbDialog = clubDialog(directory, watch) }
            return@updateJob {
                if (prompt && watch < phone) {
                    dbDialog = android.app.AlertDialog.Builder(this)
                        .setTitle("골프장 DB 업데이트")
                        .setMessage("워치 릴리즈  $watch\n스마트폰 릴리즈  $phone\n\n새로운 DB가 있습니다. 업데이트하시겠습니까?\n취소하면 스마트폰 기준 목록을 표시합니다.")
                        .setNegativeButton("취소") { _, _ -> showList() }
                        .setOnCancelListener { showList() }
                        .setPositiveButton("DB 업데이트") { _, _ -> compareDb(uri, true) }
                        .show()
                } else showList()
            }
        }
    }

    private fun compareDb(uri: Uri, fromList: Boolean = false) {
        if (!watchReady()) return
        updateJob("워치 배터리 확인 중…") {
            val reader = BntReader(ServerTree(contentResolver, uri)::open)
            val finish = UpdaterBleService.withWatch { device, io ->
                val percent = io.requireUpdatePower()
                dbProgress("워치 active.dat 조회 중…")
                val transfer = transfer(device, io)
                val pending = folderPrefs.getString("pending:$device", null)
                if (pending != null) {
                    val previous = com.google.gson.Gson().fromJson(pending, PendingUpdate::class.java)
                    transfer.awaitResult(previous)
                    appendLog("DB: 이전 요청 완료 ${previous.key.target}")
                }
                var message = ""
                val delta = transfer.compare(reader) {
                    message = if (pending == null) it else "이전 DB 업데이트 완료\n$it"
                    appendLog("DB: $it")
                }
                val result: () -> Unit = {
                    if (delta == null && fromList) requestClubs(false)
                    else if (delta == null) dbNotice(message)
                    else {
                        showDb(message)
                        dbDialog = android.app.AlertDialog.Builder(this)
                            .setTitle("DB 업데이트 주의사항")
                            .setMessage("$message\n\n" + warning(percent))
                            .setNegativeButton("취소") { _, _ -> if (fromList) requestClubs(false) }
                            .setOnCancelListener { if (fromList) requestClubs(false) }
                            .setPositiveButton("업데이트 진행") { _, _ -> sendDb(uri, device, delta, fromList) }
                            .show()
                    }
                }
                result
            }
            finish
        }
    }

    private fun sendDb(uri: Uri, expectedDevice: String, delta: Delta, fromList: Boolean) {
        if (!watchReady()) return
        updateJob("전송 전 DB 재확인 중…") {
            UpdaterBleService.withWatch { device, io ->
                check(device == expectedDevice) { "연결된 워치가 변경됐습니다. 다시 비교하세요." }
                transfer(device, io).transmit(delta, BntReader(ServerTree(contentResolver, uri)::open))
            }
            return@updateJob {
                dbNotice("완료\n워치 릴리즈  " + delta.db.release)
                if (fromList) dbDialog?.setOnDismissListener {
                    if (!isFinishing && !isDestroyed) requestClubs(false)
                }
            }
        }
    }

    private fun buildUi() {
        val scrollView = ScrollView(this).apply {
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 28 + getStatusBarHeight() + dp(8), 28, 180)
        }

        scrollView.addView(
            root,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        setContentView(scrollView)

        root.addView(TextView(this).apply {
            text = context.getString(R.string.app_name)
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
        })

        root.addView(TextView(this).apply {
            text = "BLE Connection"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 20, 0, 4)
        })

        bleStatusText = TextView(this).apply {
            text = "BLE Status: $BLE_DISPLAY_DISCONNECTED"
            textSize = 14f
            setPadding(0, 8, 0, 8)
        }
        root.addView(bleStatusText)

        scanButton = button("BLE Scan") { startScan() }
        disconnectButton = button("연결 해제") { disconnectAndClearConnection() }
        qrButton = button("QR") { launchQr() }
        root.addView(row(scanButton, qrButton, disconnectButton).apply {
            (qrButton.layoutParams as LinearLayout.LayoutParams).weight = 0.5f
        })

        root.addView(label("BLE Devices"))

        deviceAdapter = object : ArrayAdapter<String>(
            this,
            android.R.layout.simple_list_item_1,
            deviceTexts
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                val textView = view.findViewById<TextView>(android.R.id.text1)

                textView.setTextColor(Color.WHITE)
                textView.textSize = 14f
                textView.setPadding(16, 12, 16, 12)
                view.setBackgroundColor(Color.BLACK)

                return view
            }
        }

        deviceList = ListView(this).apply {
            adapter = deviceAdapter
            choiceMode = ListView.CHOICE_MODE_SINGLE
            setBackgroundColor(Color.BLACK)
            cacheColorHint = Color.BLACK
            divider = null
            isVerticalScrollBarEnabled = true
            isFastScrollEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS

            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                        v.parent.requestDisallowInterceptTouchEvent(true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        v.parent.requestDisallowInterceptTouchEvent(false)
                }
                false
            }

            setOnItemClickListener { _, _, position, _ ->
                connectDevice(devices[position])
            }
        }

        root.addView(
            deviceList,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(220)
            ).apply {
                setMargins(0, 8, 0, 20)
            }
        )

        root.addView(View(this).apply {
            setBackgroundColor(0xFF999999.toInt())
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            2
        ).apply {
            setMargins(0, dp(8), 0, dp(20))
        })


        firmwareButton = button("펌웨어 업데이트") { requestFirmware() }
        dbButton = button("DB 업데이트") { requestDb() }
        root.addView(row(
            firmwareButton,
            dbButton
        ))
        clubButton = button("골프장 목록") { requestClubs() }
        musicButton = button("음악 관리") { showMusicMenu() }
        root.addView(row(clubButton, musicButton))
        faceButton = button("나만의 워치 페이스") { showFaceHistory() }
        faceButton.textSize = 13f
        root.addView(row(button("알림설정") { showAlertSettings() }, faceButton))
        root.addView(row(button("워치 설정") { showWatchSettings() }))
        dbStatus = TextView(this)
        root.addView(dbStatus)

        root.addView(TextView(this).apply {
            text = "LOG"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, 4)
        })

        logTextView = TextView(this).apply {
            text = ""
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.BLACK)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }

        logScrollView = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS

            addView(
                logTextView,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )

            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                        v.parent.requestDisallowInterceptTouchEvent(true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        v.parent.requestDisallowInterceptTouchEvent(false)
                }
                false
            }
        }

        root.addView(
            logScrollView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(540)
            ).apply {
                setMargins(0, 8, 0, 20)
            }
        )
    }

    private fun requestPostNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            hasPermission(Manifest.permission.POST_NOTIFICATIONS)) {
            checkStartupRoot()
            return
        }

        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
            REQUEST_CODE_POST_NOTIFICATIONS
        )
    }

    private fun ensurePermissions(): Boolean {
        val missing = missingRequiredRuntimePermissions()

        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(
                this,
                missing.toTypedArray(),
                REQUEST_CODE_RUNTIME_PERMISSIONS
            )
            return false
        }

        return true
    }

    private fun hasRequiredRuntimePermissions(): Boolean {
        return missingRequiredRuntimePermissions().isEmpty()
    }

    private fun missingRequiredRuntimePermissions(): List<String> {
        val missing = mutableListOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!hasPermission(Manifest.permission.BLUETOOTH_SCAN)) {
                missing += Manifest.permission.BLUETOOTH_SCAN
            }
            if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
                missing += Manifest.permission.BLUETOOTH_CONNECT
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !hasAnyLocationPermission()) {
            missing += Manifest.permission.ACCESS_FINE_LOCATION
            missing += Manifest.permission.ACCESS_COARSE_LOCATION
        }

        return missing.distinct()
    }


    private fun hasAnyLocationPermission(): Boolean {
        return hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) ||
            hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        when (requestCode) {
            WatchSettingsUi.PERMISSION -> settingsUi?.permissionResult(
                grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
            NotificationSettingsDialog.CONTACTS -> alertDialog?.refreshPermissions()
            REQUEST_CODE_RUNTIME_PERMISSIONS -> {
                val resumeQr = pendingQr
                pendingQr = false
                if (hasRequiredRuntimePermissions()) {
                    startAndQueryUpdaterBleService()
                    if (resumeQr) launchQr() else requestPostNotificationPermissionIfNeeded()
                } else {
                    setBleStatusDisconnected("Required BLE/location permission missing")
                    setAgpsStatus("Permission missing; service not started")
                    checkStartupRoot()
                }
            }

            REQUEST_CODE_POST_NOTIFICATIONS -> {
                appendLog(
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                        hasPermission(Manifest.permission.POST_NOTIFICATIONS)
                    ) {
                        "Foreground service notification permission granted"
                    } else {
                        "Foreground service notification permission not granted"
                    }
                )
                checkStartupRoot()
            }
        }
    }

    private fun registerUpdaterServiceReceiver() {
        if (UpdaterServiceReceiverRegistered) return

        val filter = IntentFilter(UpdaterBleService.ACTION_AGPS_STATUS)

        ContextCompat.registerReceiver(
            this,
            UpdaterServiceStatusReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        UpdaterServiceReceiverRegistered = true
        appendLog("Updater BLE/AGPS service receiver registered")
    }

    private fun unregisterUpdaterServiceReceiver() {
        if (!UpdaterServiceReceiverRegistered) return

        try {
            unregisterReceiver(UpdaterServiceStatusReceiver)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Updater service receiver already unregistered", e)
        } finally {
            UpdaterServiceReceiverRegistered = false
        }
    }

    private fun startAndQueryUpdaterBleService() {
        val savedConnection = UpdaterConnectionStore.read(this)
        if (!savedConnection.connectionDesired || savedConnection.deviceAddress.isNullOrBlank()) {
            UpdaterServiceStartRequested = false
            appendLog("BLE service standby: no saved watch connection")
            return
        }

        try {
            UpdaterBleService.start(this)
            UpdaterServiceStartRequested = true
            appendLog("Updater BLE/AGPS foreground service start requested")
            queryUpdaterBleServiceStatus()
        } catch (e: Exception) {
            Log.e(TAG, "Updater BLE/AGPS service start failed", e)
            setAgpsStatus("Service start failed: ${e.message}")
        }
    }

    private fun queryUpdaterBleServiceStatus() {
        if (!UpdaterServiceStartRequested) return

        try {
            UpdaterBleService.queryStatus(this)
        } catch (e: Exception) {
            Log.e(TAG, "Updater BLE/AGPS service status query failed", e)
            appendLog("AGPS service query failed: ${e.message}")
        }
    }

    private lateinit var qrButton: Button
    private var qrAgpsBusy = false
    private var pendingQr = false

    private fun qrBusy() = dbWorker != null || FirmwareOta.state?.running == true ||
        MusicTransfer.state?.running == true || FaceTransfer.state?.running == true ||
        qrAgpsBusy || UpdaterBleService.agpsBusy() || BleConnector.isSendStream()

    private fun refreshQr() {
        if (::qrButton.isInitialized) qrButton.isEnabled = !qrBusy()
    }

    private fun launchQr() {
        if (qrBusy()) {
            Toast.makeText(this, "전송 완료 후 다시 시도하세요.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!ensurePermissions()) { pendingQr = true; return }
        scanner.scan(false)
        startActivityForResult(Intent(this, WatchQrActivity::class.java), REQUEST_QR)
    }

    private fun startScan() {
        if (!ensurePermissions()) return

        if (sessionReady()) setBleStatusConnected()
        devices.clear()
        deviceTexts.clear()
        deviceAdapter.notifyDataSetChanged()

        if (!sessionReady()) setBleStatus("Scanning FITMADE-Y")
        scanner.scan(true)
    }

    private fun connectDevice(device: BleDevice) {
        if (!ensurePermissions()) return

        bleConnectInProgress = true
        scanner.scan(false)

        val address = getDeviceAddress(device)
        if (address.isNullOrBlank()) {
            bleConnectInProgress = false
            setBleStatusDisconnected("Selected BLE device address is unavailable")
            return
        }
        connectAddress(address, getDeviceName(device))
    }

    private fun connectAddress(address: String, name: String, fromQr: Boolean = false) {
        bleConnectInProgress = true
        setBleStatus("Connecting: $name / $address")

        UpdaterServiceStartRequested = true
        UpdaterBleService.connect(
            this,
            deviceAddress = address,
            deviceName = name,
            fromQr = fromQr
        )
        bleStatusText.postDelayed({ queryUpdaterBleServiceStatus() }, 350L)
    }

    private fun disconnectAndClearConnection() {
        try {
            scanner.scan(false)
        } catch (e: Exception) {
            Log.w(TAG, "Scanner stop failed during disconnect", e)
        }

        try {
            UpdaterBleService.disconnect(this)
        } catch (e: Exception) {
            Log.w(TAG, "Updater service disconnect request failed", e)
            appendLog("Service disconnect request failed: ${e.message}")
        }
        UpdaterServiceStartRequested = false

        runOnUiThread {
            devices.clear()
            deviceTexts.clear()
            if (::deviceAdapter.isInitialized) {
                deviceAdapter.notifyDataSetChanged()
            }
            if (::deviceList.isInitialized) {
                deviceList.clearChoices()
            }
        }

        setBleStatusDisconnected("Connection cleared by user")
        setAgpsStatus("연결 끊김; AGPS 대기")
        appendLog("Connection cleared by user")
    }


    private fun setBleStatus(text: String, log: Boolean = true) {
        if (log) {
            appendLog("BLE: $text")
        }

        runOnUiThread {
            bleStatusText.text = "BLE Status: $text"
        }
    }

    private fun setBleStatusReconnecting(text: String) {
        bleUiConnected = false
        bleConnectInProgress = true
        runOnUiThread {
            faceHistoryDialog?.connectionChanged(null)
            bleStatusText.text = "BLE Status: $text"
            bleStatusText.setTextColor(Color.rgb(220, 140, 0))
        }
    }

    private fun setBleStatusConnected() {
        if (!sessionReady()) {
            setBleStatusReconnecting("CONNECTING")
            return
        }
        bleUiConnected = true
        bleConnectInProgress = false
        appendLog("BLE: $BLE_DISPLAY_CONNECTED")

        runOnUiThread {
            faceHistoryDialog?.connectionChanged(currentFaceAddress())
            if (::dbStatus.isInitialized && dbStatus.text.toString() in listOf(connectionHint, preparingHint)) {
                dbStatus.text = ""
                dbStatus.setPadding(0, 0, 0, 0)
            }
            bleStatusText.text = buildHighlightedBleStatus(
                statusText = BLE_DISPLAY_CONNECTED,
                color = Color.BLUE
            )
        }
    }

    private fun setBleStatusDisconnected(reason: String? = null) {
        bleUiConnected = false
        bleConnectInProgress = false
        if (!reason.isNullOrBlank()) {
            appendLog("BLE: $reason")
        } else {
            appendLog("BLE: $BLE_DISPLAY_DISCONNECTED")
        }

        runOnUiThread {
            faceHistoryDialog?.connectionChanged(null)
            if (::dbStatus.isInitialized && dbStatus.text.toString() == preparingHint) {
                dbStatus.text = connectionHint
            }
            bleStatusText.text = buildHighlightedBleStatus(
                statusText = BLE_DISPLAY_DISCONNECTED,
                color = Color.RED
            )
        }
    }

    private fun buildHighlightedBleStatus(statusText: String, color: Int): SpannableString {
        val fullText = "BLE Status: $statusText"
        val start = fullText.indexOf(statusText)
        val end = start + statusText.length

        return SpannableString(fullText).apply {
            if (start >= 0) {
                setSpan(
                    ForegroundColorSpan(color),
                    start,
                    end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
    }

    private fun setAgpsStatus(text: String, log: Boolean = true) {
        if (log) {
            appendLog("AGPS: $text")
        }
    }

    private fun appendLog(message: String, at: Long = System.currentTimeMillis(), weather: Boolean = false) {
        val timestamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(at))
        val cleanMessage = if (weather) message.trim() else message.replace('\n', ' ').trim()
        val line = "[$timestamp] $cleanMessage"

        // Weather details include the area name. Keep them in the in-app log only.
        if (!weather) Log.d(TAG, "UI_LOG $cleanMessage")

        runOnUiThread {
            if (weather) transferLogLines.addAll(line.lines()) else transferLogLines.add(line)

            while (transferLogLines.size > MAX_LOG_LINES) {
                transferLogLines.removeAt(0)
            }

            if (::logTextView.isInitialized) {
                logTextView.text = transferLogLines.joinToString("\n")
            }

            if (::logScrollView.isInitialized) {
                logScrollView.post {
                    logScrollView.fullScroll(View.FOCUS_DOWN)
                }
            }
        }
    }

    private fun sortScannedDevicesByRssi() {
        devices.sortWith(
            compareByDescending<BleDevice> { it.mRssi }
                .thenBy { getDeviceAddress(it).orEmpty() }
        )

        deviceTexts.clear()
        deviceTexts.addAll(
            devices.map { device ->
                val name = getDeviceName(device)
                val address = getDeviceAddress(device).orEmpty()
                "$name\n$address  RSSI:${device.mRssi}"
            }
        )

        if (::deviceAdapter.isInitialized) {
            deviceAdapter.notifyDataSetChanged()
        }
    }

    private fun getDeviceAddress(device: BleDevice): String? {
        return device.mAddress ?: device.mBluetoothDevice?.address
    }

    private fun getDeviceName(device: BleDevice): String {
        return device.mName?.takeIf { it.isNotBlank() } ?: "Unknown"
    }

    private fun label(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 18, 0, 6)
        }
    }

    private fun button(text: String, action: () -> Unit): Button {
        return Button(this).apply {
            this.text = text
            setOnClickListener { action() }
        }
    }

    private fun row(vararg views: View): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            views.forEach {
                addView(
                    it,
                    LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f
                    )
                )
            }
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun getStatusBarHeight(): Int {
        val resourceId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resourceId > 0) {
            resources.getDimensionPixelSize(resourceId)
        } else {
            dp(24)
        }
    }
}

