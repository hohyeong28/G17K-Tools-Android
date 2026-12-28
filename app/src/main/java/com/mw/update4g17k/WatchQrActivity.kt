package com.mw.update4g17k

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.*
import android.view.*
import android.widget.*
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.*
import com.szabh.smable3.component.BleConnector

class WatchQrActivity : Activity() {
    private lateinit var reader: DecoratedBarcodeView
    private lateinit var status: TextView
    private lateinit var retry: Button
    private val handler = Handler(Looper.getMainLooper())
    private var search: ScanCallback? = null
    private var scanner: BluetoothLeScanner? = null
    private var target: String? = null
    private var active = false
    private var reading = false
    private val timeout = Runnable { fail("15초 동안 워치를 찾지 못했습니다. 워치를 가까이 두고 다시 시도하세요.") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        target = savedInstanceState?.getString("target")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setOnApplyWindowInsetsListener { view, insets ->
                view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                insets
            }
        }
        status = TextView(this).apply {
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(32, 48, 32, 32)
        }
        panel.addView(status)
        reader = DecoratedBarcodeView(this).apply {
            setStatusText("")
            barcodeView.decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
            barcodeView.addStateListener(object : CameraPreview.StateListener {
                override fun cameraError(error: Exception) {
                    if (active && reading) fail("카메라를 열 수 없습니다. 카메라 사용 상태를 확인하세요.")
                }
                override fun previewSized() {}
                override fun previewStarted() {}
                override fun previewStopped() {}
                override fun cameraClosed() {}
            })
        }
        panel.addView(reader, LinearLayout.LayoutParams(-1, 0, 1f))
        retry = Button(this).apply {
            text = "다시 시도"
            setOnClickListener { if (target == null) openCamera() else findTarget() }
        }
        panel.addView(LinearLayout(this).apply {
            addView(Button(context).apply { text = "취소"; setOnClickListener { finish() } },
                LinearLayout.LayoutParams(0, -2, 1f))
            addView(retry, LinearLayout.LayoutParams(0, -2, 1f))
        })
        setContentView(panel)
    }

    override fun onResume() {
        super.onResume()
        active = true
        if (target != null) findTarget() else if (retry.isEnabled && status.text.isNotEmpty()) return else openCamera()
    }

    override fun onPause() {
        active = false
        stopSearch()
        reading = false
        reader.pause()
        super.onPause()
    }

    override fun onSaveInstanceState(out: Bundle) {
        out.putString("target", target)
        super.onSaveInstanceState(out)
    }

    private fun openCamera() {
        retry.isEnabled = false
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            status.text = "QR 코드를 읽으려면 카메라 권한이 필요합니다."
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
            return
        }
        reading = true
        status.text = "워치의 QR 코드를 화면 안에 맞춰 주세요."
        reader.decodeContinuous { result ->
            if (!active || !reading || isFinishing) return@decodeContinuous
            val address = WatchQr.parse(result.text.orEmpty())
            if (address == null) {
                status.text = "G17K 연결용 QR 코드가 아닙니다.\n워치의 QR 코드를 다시 비춰 주세요."
                return@decodeContinuous
            }
            reading = false
            reader.pause()
            target = address
            findTarget()
        }
        reader.resume()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != 1) return
        if (results.firstOrNull() != PackageManager.PERMISSION_GRANTED)
            fail("카메라 권한이 필요합니다. 권한 요청이 나오지 않으면 앱 설정에서 허용하세요.")
        else if (active && !reading) openCamera()
    }

    private fun fail(message: String) {
        stopSearch()
        reading = false
        reader.pause()
        status.text = message
        retry.isEnabled = true
    }

    private fun stopSearch() {
        handler.removeCallbacks(timeout)
        val callback = search
        search = null
        if (callback != null && (Build.VERSION.SDK_INT < 31 ||
                checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED)) {
            runCatching { scanner?.stopScan(callback) }
        }
        scanner = null
    }

    private fun found(address: String) {
        stopSearch()
        setResult(RESULT_OK, Intent().putExtra("mac", address))
        finish()
    }

    // No change to the saved target until an exact match has been seen.
    private fun findTarget() {
        val address = target ?: return
        if (!active || search != null || isFinishing) return
        retry.isEnabled = false
        status.text = "워치를 찾는 중…\n$address"
        try {
            if (BleConnector.isAvailable() && BleConnector.mBluetoothGatt?.device?.address == address) {
                found(address)
                return
            }
            val le = getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
                ?: return fail("블루투스를 켜고 다시 시도하세요.")
            val callback = object : ScanCallback() {
                override fun onScanResult(type: Int, result: ScanResult) {
                    if (this !== search || !active || isFinishing) return
                    try {
                        val name = result.scanRecord?.deviceName?.takeIf { it.isNotBlank() } ?: result.device.name
                        if (WatchQr.matches(address, result.device.address, name)) found(address)
                    } catch (_: SecurityException) { fail("블루투스 권한을 확인하세요.") }
                }
                override fun onScanFailed(errorCode: Int) {
                    if (this === search) fail("워치 검색 실패 ($errorCode). 잠시 후 다시 시도하세요.")
                }
            }
            search = callback
            scanner = le
            handler.postDelayed(timeout, WatchQr.TIMEOUT_MS)
            le.startScan(listOf(ScanFilter.Builder().setDeviceAddress(address).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        } catch (_: SecurityException) {
            fail("블루투스 권한을 확인하세요.")
        } catch (_: IllegalStateException) {
            fail("블루투스를 켜고 다시 시도하세요.")
        }
    }
}