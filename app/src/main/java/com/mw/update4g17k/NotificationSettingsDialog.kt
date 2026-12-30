package com.mw.update4g17k

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.net.toUri
import java.text.Collator
import java.util.concurrent.Executors

internal class NotificationSettingsDialog(
    private val activity: Activity,
    state: Bundle?,
    onDismiss: () -> Unit
) {
    companion object {
        const val CONTACTS = 1010
    }

    private data class App(val pkg: String, val label: String)
    private val saved = NotificationSettingsStore.read(activity) ?: AlertSettings()
    private val selected = (state?.getStringArrayList("apps") ?: saved.apps).toMutableSet()
    private var expanded = state?.getBoolean("expanded") ?: false
    private var requestedContacts = state?.getBoolean("requestedContacts") ?: false
    private val loader = Executors.newSingleThreadExecutor()
    private val apps = mutableListOf<App>()
    private val rows = mutableListOf<App>()
    private val list = ListView(activity)
    private val access = Button(activity)
    private val contacts = Button(activity)
    private val calls = toggle("전화 알림", state?.getBoolean("calls") ?: saved.calls)
    private val messages = toggle("메시지 알림", state?.getBoolean("messages") ?: saved.messages)
    private val sms = CheckBox(activity).apply {
        text = "문자 메시지"
        textSize = 16f
        minHeight = dp(48)
        isChecked = state?.getBoolean("sms") ?: saved.sms
    }
    private val more = Button(activity)
    private val dialog: AlertDialog
    private var loaded = false
    private var defaultSms: String? = null
    private var closed = false

    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun isEnabled(position: Int) = messages.isChecked

        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val item = rows[position]
            val row = recycled as? FrameLayout ?: FrameLayout(activity).apply {
                setPadding(dp(20), 0, dp(20), 0)
                addView(CheckBox(activity))
            }
            val box = (row.getChildAt(0) as CheckBox).apply {
                minHeight = dp(50)
                textSize = 16f
                compoundDrawablePadding = dp(10)
            }
            box.setOnCheckedChangeListener(null)
            box.text = item.label
            box.isEnabled = messages.isChecked
            box.isChecked = item.pkg in selected
            box.setOnCheckedChangeListener { _, checked ->
                if (checked) selected.add(item.pkg) else selected.remove(item.pkg)
            }
            if (!closed && box.tag != item.pkg) {
                box.tag = item.pkg
                box.setCompoundDrawablesRelative(null, null, null, null)
                loader.execute {
                    val icon = runCatching { activity.packageManager.getApplicationIcon(item.pkg) }.getOrNull()
                    activity.runOnUiThread {
                        if (!closed && box.tag == item.pkg) {
                            icon?.setBounds(0, 0, dp(28), dp(28))
                            box.setCompoundDrawablesRelative(icon, null, null, null)
                        }
                    }
                }
            }
            return row
        }
    }

    init {
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), 0)
            addView(TextView(activity).apply {
                text = "선택한 알림의 발신자와 내용을 연결된 워치에 보냅니다. 연락처를 허용하면 전화 수신 시 주소록의 이름과 번호를 함께 표시할 수 있습니다."
                textSize = 14f
                setPadding(0, dp(4), 0, dp(8))
            })
            addView(access)
            addView(contacts)
            addView(calls)
            addView(messages)
            addView(sms)
        }
        list.addHeaderView(header, null, false)
        list.addFooterView(more, null, false)
        list.adapter = adapter
        list.divider = null
        list.isVerticalScrollBarEnabled = true
        dialog = AlertDialog.Builder(activity).setTitle("알림설정")
            .setView(list).setNegativeButton("취소", null).setPositiveButton("저장", null).create()
        dialog.setOnDismissListener {
            closed = true
            loader.shutdownNow()
            onDismiss()
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { save() }
        access.setOnClickListener {
            openSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        contacts.setOnClickListener {
            if (canReadContacts() || (requestedContacts &&
                    !activity.shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS))) {
                openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    ("package:" + activity.packageName).toUri()))
            } else {
                requestedContacts = true
                activity.requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), CONTACTS)
            }
        }
        messages.setOnCheckedChangeListener { _, _ -> updateRows() }
        more.setOnClickListener {
            expanded = !expanded
            updateRows()
        }
        refreshPermissions()
        updateRows()
        loadApps()
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density + 0.5f).toInt()

    private fun toggle(label: String, checked: Boolean) = Switch(activity).apply {
        text = label
        textSize = 17f
        gravity = Gravity.CENTER_VERTICAL
        setTypeface(typeface, Typeface.BOLD)
        minHeight = dp(52)
        isChecked = checked
    }

    private fun canReadContacts() =
        activity.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun refreshPermissions() {
        access.text = if (NotificationSettingsStore.access(activity)) "알림 접근 허용됨 · 설정" else "알림 접근 허용하기"
        contacts.text = if (canReadContacts()) "연락처 허용됨 · 설정" else "연락처 허용하기 (선택)"
    }

    private fun openSettings(intent: Intent) {
        runCatching { activity.startActivity(intent) }.onFailure {
            toast("휴대폰 설정에서 권한을 변경하세요.")
        }
    }

    private fun updateRows() {
        val enabled = messages.isChecked
        sms.isEnabled = enabled && defaultSms != null
        more.isEnabled = enabled && loaded
        rows.clear()
        rows.addAll(apps.filter { expanded || it.pkg in WatchApps.messengers || it.pkg in selected })
        more.text = when {
            !loaded -> "설치 앱 확인 중…"
            expanded -> "기타 설치 앱 접기"
            else -> "기타 설치 앱 보기 (" + (apps.size - rows.size) + ")"
        }
        more.visibility = if (loaded && !expanded && rows.size == apps.size) View.GONE else View.VISIBLE
        adapter.notifyDataSetChanged()
    }

    @Suppress("DEPRECATION")
    private fun loadApps() {
        loader.execute {
            val pm = activity.packageManager
            val default = NotificationSettingsStore.smsPackage(activity)
            val dialer = NotificationSettingsStore.dialer(activity)
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val packages = runCatching { pm.queryIntentActivities(launcher, 0) }.getOrDefault(emptyList())
                .map { it.activityInfo.packageName }.toSet() + WatchApps.messengers
            val collator = Collator.getInstance()
            val found = packages.filter { it != default && it != dialer && it != activity.packageName &&
                it !in NotificationSettingsStore.phonePackages }.mapNotNull { pkg ->
                runCatching {
                    val info = pm.getApplicationInfo(pkg, 0)
                    if (info.enabled) App(pkg, pm.getApplicationLabel(info).toString()) else null
                }.getOrNull()
            }.sortedWith(compareBy<App> { WatchApps.messengers.indexOf(it.pkg).takeIf { i -> i >= 0 } ?: 100 }
                .thenComparator { a, b -> collator.compare(a.label, b.label) })
            val smsName = default?.let { runCatching { pm.getApplicationLabel(pm.getApplicationInfo(it, 0)) }.getOrNull() }
            val smsIcon = default?.let { runCatching { pm.getApplicationIcon(it) }.getOrNull() }
            activity.runOnUiThread {
                if (closed) return@runOnUiThread
                defaultSms = default
                sms.text = when {
                    default == null -> "문자 메시지 (기본 앱 없음)"
                    smsName != null -> "문자 메시지 (" + smsName + ")"
                    else -> "문자 메시지"
                }
                smsIcon?.setBounds(0, 0, dp(28), dp(28))
                sms.compoundDrawablePadding = dp(10)
                sms.setCompoundDrawablesRelative(smsIcon, null, null, null)
                apps.addAll(found)
                loaded = true
                updateRows()
            }
        }
    }

    private fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()

    private fun save() {
        if (messages.isChecked && !loaded) return toast("앱 목록을 확인하고 있습니다.")
        if (messages.isChecked && !(sms.isChecked && defaultSms != null) && apps.none { it.pkg in selected }) {
            return toast("문자 메시지 또는 앱을 선택하세요.")
        }
        val value = AlertSettings(calls.isChecked, messages.isChecked, sms.isChecked, selected.toSet())
        NotificationSettingsStore.save(activity, value)
        if ((value.calls || value.messages) && !NotificationSettingsStore.access(activity)) {
            toast("설정을 저장했습니다. 알림을 받으려면 알림 접근을 허용하세요.")
        }
        dismiss()
    }

    fun draft() = Bundle().apply {
        putBoolean("calls", calls.isChecked)
        putBoolean("messages", messages.isChecked)
        putBoolean("sms", sms.isChecked)
        putBoolean("expanded", expanded)
        putBoolean("requestedContacts", requestedContacts)
        putStringArrayList("apps", ArrayList(selected))
    }

    fun dismiss() = dialog.dismiss()
}
