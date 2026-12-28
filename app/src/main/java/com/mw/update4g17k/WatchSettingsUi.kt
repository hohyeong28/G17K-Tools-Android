package com.mw.update4g17k

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.text.InputType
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
    private var sosEditor: AlertDialog? = null
    private var picked: ((String, String) -> Unit)? = null
    private var permission: ((Boolean) -> Unit)? = null
    private var onWatchSos: ((SosSetting) -> Unit)? = null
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

    private fun updateSosStatus(value: SosSetting) {
        sosStatus.text = when {
            value.number.isEmpty() -> "등록된 번호 없음"
            else -> "•••• " + value.number.takeLast(4) + if (value.enabled) "   ·   사용 중" else "   ·   꺼짐"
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
            setOnClickListener { if (progress == null && connected()) action() }
        }
    }

    fun show() {
        sosStatus.text = "긴급 전화번호 1개  ·  사용 설정"
        cityStatus.text = "도시 추가 및 순서 변경  ·  최대 5개"
        updateContacts()
        val content = column().apply {
            addView(row("SOS 긴급 연락", sosStatus) {
                run("SOS 설정을 불러오는 중", { it.readSos() }) { editSos(it) }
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
            if (alive) {
                updateSosStatus(value)
                onWatchSos?.invoke(value)
            }
        }
        bridge.cityDeleted = { id ->
            if (alive) observedCities?.let { updateCities(it.filterNot { item -> item.id == id }) }
        }
    }

    private fun release() {
        bridge.sosUpdate = null
        bridge.cityDeleted = null
        onWatchSos = null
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

    fun <T> run(message: String, work: (WatchSettingsIo) -> T, success: (T) -> Unit) {
        if (!alive || progress != null || !connected()) return
        val line = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(22), dp(20), dp(22))
            addView(ProgressBar(activity), dp(32), dp(32))
            addView(TextView(activity).apply { text = message; setPadding(dp(16), 0, 0, 0) })
        }
        progress = AlertDialog.Builder(activity).setView(line).setCancelable(false).show()
        thread(name = "watch-settings") {
            var sos: SosSetting? = null
            var cities: List<WatchCity>? = null
            val result = runCatching {
                bridge.execute(true) { delegate ->
                    work(object : WatchSettingsIo by delegate {
                        override fun readSos() = delegate.readSos().also { sos = it }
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
                    sos?.let(::updateSosStatus)
                    cities?.let(::updateCities)
                }
                result.fold(onSuccess = {
                    log("[워치 설정] " + message + " · 완료")
                    success(it)
                }, onFailure = {
                    log("[워치 설정] " + message + " · 실패")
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

    private fun editSos(initial: SosSetting) {
        var original = initial
        val enabled = Switch(activity).apply {
            text = "SOS 사용"
            textSize = 17f
            isChecked = initial.enabled
            minHeight = dp(52)
        }
        val number = EditText(activity).apply {
            hint = "긴급 전화번호"
            inputType = InputType.TYPE_CLASS_PHONE
            setSingleLine()
            setText(initial.number)
            isSaveEnabled = false
        }
        val changes = TextView(activity).apply { visibility = View.GONE }
        val pick = Button(activity).apply {
            text = "연락처에서 선택"
            setOnClickListener {
                pickPhone { _, value ->
                    if (sosEditor?.isShowing == true) number.setText(value)
                }
            }
        }
        val content = column().apply {
            addView(enabled)
            addView(number)
            addView(pick)
            addView(TextView(activity).apply {
                text = "번호 1개를 등록할 수 있습니다. 저장만으로 전화를 걸지 않습니다. 실제 발신에는 워치의 블루투스 통화 연결이 필요합니다."
                setPadding(0, dp(10), 0, dp(8))
            })
            addView(changes)
        }
        val dialog = AlertDialog.Builder(activity).setTitle("SOS 긴급 연락")
            .setView(ScrollView(activity).apply { addView(content) })
            .setPositiveButton("저장", null).setNegativeButton("취소", null)
            .setNeutralButton("번호 삭제", null)
            .setOnDismissListener { onWatchSos = null; sosEditor = null }.show()
        sosEditor = dialog
        val remove = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        remove.isEnabled = original.number.isNotEmpty()
        onWatchSos = { updated ->
            if (original.number == number.text.toString() && original.enabled == enabled.isChecked) {
                original = updated
                number.setText(updated.number)
                enabled.isChecked = updated.enabled
                remove.isEnabled = updated.number.isNotEmpty()
                changes.text = "워치에서 변경된 설정을 반영했습니다."
            } else {
                changes.text = "워치에서 SOS 설정을 변경했습니다. 취소 후 다시 열어주세요."
            }
            changes.visibility = View.VISIBLE
        }
        fun confirm(desired: SosSetting) {
            val before = original
            val delete = desired.number.isEmpty()
            val action = if (delete) "번호 삭제" else "저장"
            val msg = if (delete) "워치에서 긴급 전화번호를 삭제하고 SOS를 끌까요?"
                else desired.number + "\n\n이 번호로 저장하고 SOS를 " + (if (desired.enabled) "켤까요?" else "끌까요?")
            AlertDialog.Builder(activity).setTitle("SOS 긴급 연락").setMessage(msg)
                .setPositiveButton(action) { _, _ ->
                    run("SOS 설정을 저장하고 확인하는 중", { it.saveSos(before, desired) }) {
                        dialog.dismiss()
                        toast(if (delete) "긴급 전화번호를 삭제했습니다." else "워치의 SOS 설정을 확인했습니다.")
                    }
                }.setNegativeButton("취소", null).show()
        }
        remove.setOnClickListener { confirm(SosSetting("", false)) }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = runCatching { normalizeWatchPhone(number.text.toString(), 17) }.getOrElse {
                number.error = it.message
                return@setOnClickListener
            }
            confirm(SosSetting(value, enabled.isChecked))
        }
    }
}
