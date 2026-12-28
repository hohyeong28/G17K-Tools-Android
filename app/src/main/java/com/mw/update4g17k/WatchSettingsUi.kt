package com.mw.update4g17k

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.view.Gravity
import android.view.View
import android.widget.*
import kotlin.concurrent.thread

internal class WatchSettingsUi(
    val activity: Activity,
    val address: String,
    private val bridge: SettingsBridge,
    private val log: (String) -> Unit
) {
    companion object {
        const val PICK = 1021
        const val PERMISSION = 1022
    }

    private var menu: AlertDialog? = null
    private var progress: AlertDialog? = null
    private var sosEditor: SosEditor? = null
    private var preview: Thread? = null
    private var pendingEditor = false
    private var summaryVersion = 0
    private var lastSos: SosSetting? = null
    private var pickedCaller: Pair<String, String>? = null
    private var picked: ((String, String) -> Unit)? = null
    private var permission: ((Boolean) -> Unit)? = null
    private val sosStatus = TextView(activity)
    private val cityStatus = TextView(activity)
    private val contactsStatus = TextView(activity)
    private var observedCities: List<WatchCity>? = null
    val alive get() = !activity.isFinishing && !activity.isDestroyed && menu?.isShowing == true

    private fun dp(n: Int) = (activity.resources.displayMetrics.density * n + 0.5f).toInt()
    private fun column() = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(6), dp(20), dp(6))
    }

    fun toast(message: String) {
        if (alive) Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    }

    fun sameWatch() = alive && SettingsBridge.forWatch(address) === bridge

    fun lookupCaller(number: String, result: (String?) -> Unit) {
        val context = activity.applicationContext
        thread(name = "sos-caller-id") {
            val name = SosCallerId.lookup(context, number)
            activity.runOnUiThread { if (sameWatch()) result(name) }
        }
    }

    private fun updateSosStatus(value: SosSetting?) {
        val token = ++summaryVersion
        lastSos = value
        if (pickedCaller?.first != value?.number) pickedCaller = null
        if (value == null) {
            sosStatus.text = "확인 필요  ·  눌러서 다시 조회"
            return
        }
        sosStatus.text = value.summary(pickedCaller?.second)
        if (value.number.isNotEmpty() && value.name.isNullOrBlank() && pickedCaller == null) {
            lookupCaller(value.number) { name ->
                if (token == summaryVersion && name != null) sosStatus.text = value.summary(name)
            }
        }
    }

    // One read per menu opening. Never poll, write, or take a second file
    // session while another settings action is waiting for the initial reply.
    private fun loadSummary() {
        val token = ++summaryVersion
        preview = thread(name = "sos-summary") {
            val value = runCatching { bridge.execute(false) { it.readSos() } }.getOrNull()
            activity.runOnUiThread {
                preview = null
                if (!alive) return@runOnUiThread
                if (token == summaryVersion) updateSosStatus(value?.takeIf { sameWatch() })
                if (pendingEditor) {
                    pendingEditor = false
                    openContact()
                }
            }
        }
    }

    private fun updateCities(items: List<WatchCity>) {
        observedCities = items
        cityStatus.text = "등록된 도시 " + items.size + " / 5"
    }
    private fun updateContacts() {
        val count = runCatching { FavoriteContacts.lastCount(activity, address) }.getOrNull()
        contactsStatus.text = if (count == null) "최대 50명  ·  선택 또는 직접 입력" else "마지막 전송 " + count + "명  ·  최대 50명"
    }

    private fun row(title: String, detail: TextView, action: () -> Unit): LinearLayout {
        val typed = activity.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
        val backgroundId = typed.getResourceId(0, 0)
        typed.recycle()
        return LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            setBackgroundResource(backgroundId)
            addView(column().apply {
                setPadding(0, dp(14), dp(4), dp(14))
                addView(TextView(activity).apply {
                    text = title
                    textSize = 17f
                    setTypeface(typeface, Typeface.BOLD)
                })
                detail.textSize = 14f
                detail.setPadding(0, dp(5), 0, 0)
                addView(detail)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(activity).apply { text = "›"; textSize = 26f })
            setOnClickListener {
                if (progress == null && connected()) {
                    pendingEditor = false
                    action()
                }
            }
        }
    }

    fun show() {
        sosStatus.text = "워치에서 연락처를 확인하는 중…"
        cityStatus.text = "도시 추가 및 순서 변경  ·  최대 5개"
        updateContacts()
        val content = column().apply {
            addView(row("SOS 긴급 연락", sosStatus) {
                if (preview != null) pendingEditor = true else openContact()
            })
            addView(row("세계시계", cityStatus) { WorldClocks(this@WatchSettingsUi).show() })
            addView(row("자주 사용하는 연락처", contactsStatus) { FavoriteContacts(this@WatchSettingsUi).show() })
            addView(TextView(activity).apply {
                textSize = 13f
                setPadding(0, dp(12), 0, dp(6))
                text = "휴대폰 찾기는 워치에서 시작하세요. 워치나 휴대폰 알림에서 중지할 수 있습니다."
            })
        }
        menu = AlertDialog.Builder(activity).setTitle("워치 설정")
            .setView(ScrollView(activity).apply { addView(content) })
            .setNegativeButton("닫기", null)
            .setOnDismissListener { release() }.show()
        bridge.sosUpdate = { value ->
            if (sameWatch()) {
                // Watch switch notifications have the original 20-byte layout.
                updateSosStatus(lastSos.withSwitchUpdate(value))
                sosEditor?.watchChanged(value)
            }
        }
        bridge.cityDeleted = { id ->
            if (alive) observedCities?.let { updateCities(it.filterNot { item -> item.id == id }) }
        }
        loadSummary()
    }

    private fun release() {
        bridge.sosUpdate = null
        bridge.cityDeleted = null
        ++summaryVersion
        pendingEditor = false
        lastSos = null
        pickedCaller = null
        picked = null
        permission = null
    }

    fun close() {
        release()
        progress?.dismiss()
        sosEditor?.dismiss()
        menu?.dismiss()
        menu = null
    }

    private fun connected(): Boolean {
        if (SettingsBridge.forWatch(address) === bridge) return true
        toast("연결이 변경되었습니다. 워치 설정을 닫고 다시 열어주세요.")
        return false
    }

    fun <T> run(message: String, work: (WatchSettingsIo) -> T, success: (T) -> Unit) =
        runSettings(message, work, null, success)

    private fun <T> runSettings(message: String, work: (WatchSettingsIo) -> T,
                                failure: ((Throwable) -> Unit)?, success: (T) -> Unit) {
        if (!alive || progress != null || !connected()) return
        val line = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(22), dp(20), dp(22))
            addView(ProgressBar(activity), dp(32), dp(32))
            addView(TextView(activity).apply { text = message; setPadding(dp(16), 0, 0, 0) })
        }
        progress = AlertDialog.Builder(activity).setView(line).setCancelable(false).show()
        val firstRead = preview
        thread(name = "watch-settings") {
            var cities: List<WatchCity>? = null
            val result = runCatching {
                firstRead?.join()
                bridge.execute(true) { delegate ->
                    work(object : WatchSettingsIo by delegate {
                        override fun readCities() = delegate.readCities().also { cities = it }
                    })
                }
            }
            activity.runOnUiThread {
                progress?.dismiss()
                progress = null
                if (!alive) return@runOnUiThread
                updateContacts()
                if (SettingsBridge.forWatch(address) === bridge) {
                    cities?.let(::updateCities)
                }
                result.fold(onSuccess = {
                    log("[워치 설정] " + message + " · 완료")
                    success(it)
                }, onFailure = {
                    log("[워치 설정] " + message + " · 실패")
                    if (failure != null) {
                        failure(it)
                        return@runOnUiThread
                    }
                    val detail = when (it) {
                        is IllegalArgumentException, is IllegalStateException, is java.io.IOException ->
                            it.message?.takeIf { text -> text.any { ch -> ch in '가'..'힣' } }
                        else -> null
                    }
                    AlertDialog.Builder(activity).setTitle("워치 설정 확인")
                        .setMessage(detail ?: "설정을 완료하지 못했습니다. 연결 상태를 확인하고 다시 시도하세요.")
                        .setPositiveButton("확인", null).show()
                })
            }
        }
    }

    fun requestContacts(callback: (Boolean) -> Unit) {
        if (activity.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            callback(true)
            return
        }
        permission = callback
        activity.requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), PERMISSION)
    }

    fun permissionResult(granted: Boolean) {
        val action = permission
        permission = null
        if (alive) action?.invoke(granted)
    }

    fun pickPhone(callback: (String, String) -> Unit) {
        picked = callback
        runCatching { activity.startActivityForResult(Intent(Intent.ACTION_PICK, Phone.CONTENT_URI), PICK) }
            .onFailure {
                picked = null
                toast("주소록을 열 수 없습니다. 전화번호를 직접 입력하세요.")
            }
    }

    fun contactResult(uri: Uri?) {
        val callback = picked ?: return
        picked = null
        if (uri == null || !alive || uri.scheme != "content") return
        thread(name = "watch-contact-picker") {
            val choice = runCatching {
                activity.contentResolver.query(uri, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), null, null, null)?.use {
                    if (!it.moveToFirst()) null else Pair(it.getString(0).orEmpty(), it.getString(1).orEmpty())
                }
            }.getOrNull()
            activity.runOnUiThread {
                if (!alive) return@runOnUiThread
                if (choice == null || choice.second.isBlank()) toast("번호를 가져오지 못했습니다. 직접 입력하세요.")
                else callback(choice.first, choice.second)
            }
        }
    }

    private fun openContact() {
        val loaded = lastSos
        if (loaded != null) editSos(loaded)
        else run("SOS 설정을 불러오는 중", { it.readSos() }) {
            if (sameWatch()) {
                updateSosStatus(it)
                editSos(it)
            }
        }
    }

    private fun editSos(initial: SosSetting) {
        if (!sameWatch()) return
        val editor = SosEditor(this, initial, pickedCaller?.takeIf { it.first == initial.number }?.second)
        sosEditor = editor
        editor.show { if (sosEditor === editor) sosEditor = null }
    }

    fun saveContact(before: SosSetting, desired: SosSetting, phoneLabel: String?) {
        var writeStarted = false
        runSettings("SOS 설정을 저장하고 확인하는 중", { io ->
            io.saveSos(before, desired) { writeStarted = true }
        }, { error ->
            val failure = error as? SosSaveFailure
            // Keep the user's edits if another transfer prevented the write.
            if (!writeStarted && failure == null && sameWatch()) {
                val reason = (error as? IllegalStateException)?.message
                    ?.takeIf { text -> text.any { it in '가'..'힣' } }
                    ?: "연결 상태를 확인한 뒤 다시 시도하세요."
                AlertDialog.Builder(activity).setTitle("SOS 저장을 시작하지 못했습니다")
                    .setMessage(reason).setPositiveButton("확인", null).show()
                return@runSettings
            }
            sosEditor?.dismiss()
            val actual = failure?.actual?.takeIf { sameWatch() }
            updateSosStatus(actual)
            val message = when {
                actual == null && !writeStarted -> "연결이 변경되어 저장하지 않았습니다. 워치 설정을 다시 열어주세요."
                actual == null -> "워치의 저장 상태를 확인하지 못했습니다. 전화번호와 SOS 사용 여부가 이미 변경되었을 수 있습니다.\n\n워치에서 발신 번호를 확인하고, 다시 연결한 뒤 SOS 설정을 열어주세요."
                failure.attempted -> "요청한 내용과 워치의 설정이 다릅니다. 일부만 저장되었을 수 있습니다.\n\n워치에서 다시 확인한 내용\n" + actual.confirmedDetails()
                else -> "워치의 설정이 변경되어 저장하지 않았습니다.\n\n현재 워치 설정\n" + actual.confirmedDetails()
            }
            AlertDialog.Builder(activity).setTitle("SOS 저장 확인").setMessage(message)
                .setPositiveButton("확인", null).show()
        }) {
            sosEditor?.dismiss()
            if (!sameWatch()) {
                updateSosStatus(null)
                toast("연결이 변경되었습니다. 워치에서 SOS 설정을 확인하세요.")
                return@runSettings
            }
            pickedCaller = phoneLabel?.takeIf { desired.number.isNotEmpty() && desired.name.isNullOrEmpty() }
                ?.let { desired.number to it }
            updateSosStatus(desired)
            toast(if (desired.number.isEmpty()) "긴급 연락처를 삭제했습니다." else "워치의 SOS 설정을 확인했습니다.")
        }
    }
}
