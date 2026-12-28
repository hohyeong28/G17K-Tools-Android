package com.mw.update4g17k

import android.Manifest
import android.app.AlertDialog
import android.content.DialogInterface
import android.content.pm.PackageManager
import android.text.InputType
import android.view.View
import android.widget.*
import androidx.core.widget.doAfterTextChanged

internal class SosEditor(
    private val ui: WatchSettingsUi,
    private var original: SosSetting,
    initialCaller: String?
) {
    private val activity = ui.activity
    private fun dp(n: Int) = (activity.resources.displayMetrics.density * n + .5f).toInt()
    private lateinit var dialog: AlertDialog
    private var confirmation: AlertDialog? = null
    private val enabled = Switch(activity).apply {
        text = "SOS 사용"
        textSize = 17f
        minHeight = dp(52)
        isChecked = original.enabled
    }
    private val number = EditText(activity).apply {
        hint = "긴급 전화번호"
        inputType = InputType.TYPE_CLASS_PHONE
        setSingleLine()
        setText(original.number)
        isSaveEnabled = false
    }
    private val name = original.name?.let { saved ->
        EditText(activity).apply {
            hint = "워치에 표시할 이름 (선택)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME
            setSingleLine()
            setText(saved)
            isSaveEnabled = false
        }
    }
    private val draft = SosNameDraft(original.number, original.name.orEmpty())
    private var changing = false
    private var caller: String? = initialCaller
    private var picked = initialCaller?.let { original.number to it }
    private var lookupId = 0
    private val callerText = TextView(activity).apply { textSize = 16f }
    private val useName = Button(activity).apply {
        text = "휴대폰 이름 사용"
        setOnClickListener { caller?.let { selectName(it) } }
    }
    private val permission = Button(activity).apply {
        text = "휴대폰 연락처 이름 확인"
        setOnClickListener {
            ui.requestContacts { granted ->
                if (active()) {
                    if (granted) resolveCaller()
                    else ui.toast("연락처 권한 없이도 직접 입력하거나 연락처를 선택할 수 있습니다.")
                }
            }
        }
    }
    private val preview = TextView(activity)
    private val changes = TextView(activity).apply { visibility = View.GONE }
    private fun phone() = compactWatchPhone(number.text.toString())
    private fun active() = ::dialog.isInitialized && dialog.isShowing && ui.sameWatch()

    fun show(onClose: () -> Unit) {
        val pick = Button(activity).apply {
            text = "연락처에서 선택"
            setOnClickListener {
                ui.pickPhone { displayName, phone ->
                    if (!active()) return@pickPhone
                    val target = runCatching { normalizeWatchPhone(phone, 17) }.getOrElse {
                        ui.toast("선택한 번호의 형식을 확인하고 직접 입력하세요.")
                        return@pickPhone
                    }
                    val identity = SosCallerId.clean(displayName)
                    picked = identity?.let { target to it }
                    setFields(target, if (name != null) SosWatchFont.filter(identity.orEmpty()) else "")
                    if (name != null && identity != null && identity != name.text.toString()) {
                        ui.toast("워치에서 표시할 수 없는 문자를 제외했습니다. 저장할 이름을 확인하세요.")
                    }
                }
            }
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(6), dp(20), dp(8))
            addView(enabled)
            addView(number)
            addView(callerText)
            addView(permission)
            if (name != null) {
                addView(name)
                addView(preview)
                addView(useName)
            }
            addView(pick)
            addView(TextView(activity).apply {
                val help = if (name == null) "이 워치에는 전화번호만 저장됩니다. 휴대폰 이름은 앱에서만 표시됩니다."
                    else "워치 이름은 한글 최대 10자(32바이트)입니다. 지원하지 않는 글자와 이모지는 제외됩니다."
                text = help + "\n\n저장만으로 전화를 걸지 않습니다. 실제 발신에는 워치의 블루투스 통화 연결이 필요합니다."
                setPadding(0, dp(10), 0, dp(8))
            })
            addView(changes)
        }
        dialog = AlertDialog.Builder(activity).setTitle("SOS 긴급 연락")
            .setView(ScrollView(activity).apply { addView(content) })
            .setPositiveButton("저장", null).setNegativeButton("취소", null)
            .setNeutralButton("번호 삭제", null)
            .setOnDismissListener {
                ++lookupId
                confirmation?.dismiss()
                onClose()
            }.show()
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).apply {
            isEnabled = original.number.isNotEmpty()
            setOnClickListener { confirm(SosSetting("", false, name?.let { "" })) }
        }
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener { prepareSave() }
        number.doAfterTextChanged {
            if (!changing) {
                setNameText(draft.label(phone()))
                resolveCaller()
            }
        }
        name?.doAfterTextChanged {
            if (!changing) {
                draft.typed(phone(), it.toString())
                refreshLabels()
            }
        }
        resolveCaller()
    }

    fun dismiss() {
        ++lookupId
        confirmation?.dismiss()
        dialog.dismiss()
    }

    private fun setNameText(label: String) {
        if (name == null || name.text.toString() == label) return
        changing = true
        name.setText(label)
        changing = false
    }

    private fun selectName(label: String) {
        val filtered = SosWatchFont.filter(label)
        if (filtered.isEmpty()) {
            ui.toast("이 이름에는 워치에서 표시할 수 있는 글자가 없습니다.")
            return
        }
        draft.bind(phone(), filtered)
        setNameText(filtered)
        refreshLabels()
    }

    private fun setFields(phone: String, label: String) {
        changing = true
        number.setText(phone)
        name?.setText(label)
        changing = false
        draft.bind(phone, label)
        resolveCaller()
    }

    // Never apply an address-book result to a subsequent number or edit session.
    // This lookup is for the phone screen only and never runs in a BLE transaction.
    private fun resolveCaller() {
        val token = ++lookupId
        val key = phone()
        caller = picked?.takeIf { it.first == key }?.second
        val granted = activity.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        permission.visibility = if (!granted && caller == null && key.isNotEmpty() &&
            name?.text.isNullOrBlank()) View.VISIBLE else View.GONE
        refreshLabels()
        if (!granted || caller != null || key.length !in 3..17) return
        number.postDelayed({
            if (active() && token == lookupId) {
                ui.lookupCaller(key) { value ->
                    if (active() && token == lookupId && phone() == key) {
                        caller = value
                        refreshLabels()
                    }
                }
            }
        }, 250L)
    }

    private fun refreshLabels() {
        val raw = name?.text?.toString().orEmpty()
        val filtered = SosWatchFont.filter(raw)
        val mobile = caller
        callerText.visibility = if (mobile != null && mobile != raw) View.VISIBLE else View.GONE
        callerText.text = mobile?.let { "휴대폰 연락처  $it" }.orEmpty()
        useName.visibility = if (mobile != null && name != null &&
            SosWatchFont.filter(mobile).let { it.isNotEmpty() && it != filtered }) View.VISIBLE else View.GONE
        val warning = when {
            draft.needsApproval(phone()) -> "번호가 바뀌었습니다. 저장할 때 이름을 다시 확인해주세요."
            raw.isNotBlank() && filtered.isEmpty() -> "이 이름은 워치에 표시되지 않습니다."
            raw != filtered -> "워치에 표시할 이름  $filtered"
            else -> ""
        }
        preview.text = warning
        preview.visibility = if (warning.isNotEmpty()) View.VISIBLE else View.GONE
    }

    fun watchChanged(update: SosSetting) {
        confirmation?.dismiss()
        if (original.number == phone() && original.enabled == enabled.isChecked &&
            original.name == name?.text?.toString() && original.number == update.number) {
            original = original.copy(enabled = update.enabled)
            enabled.isChecked = original.enabled
            changes.text = "워치에서 변경된 SOS 사용 설정을 반영했습니다."
        } else {
            changes.text = "워치에서 SOS 설정을 변경했습니다. 취소 후 다시 열어주세요."
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled = false
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).isEnabled = false
        }
        changes.visibility = View.VISIBLE
    }

    private fun prepareSave() {
        val value = runCatching { normalizeWatchPhone(number.text.toString(), 17) }.getOrElse {
            number.error = it.message
            number.requestFocus()
            return
        }
        val displayName = name?.let { field ->
            runCatching { normalizeSosName(SosWatchFont.filter(field.text.toString())) }.getOrElse {
                field.error = it.message
                field.requestFocus()
                return
            }
        }
        val desired = SosSetting(value, enabled.isChecked, displayName)
        if (!displayName.isNullOrEmpty() && draft.needsApproval(value)) {
            confirmation = AlertDialog.Builder(activity).setTitle("새 번호에 사용할 이름 확인")
                .setMessage("이름을 입력한 뒤 전화번호가 변경되었습니다.\n\n$displayName\n$value\n\n이 이름을 새 번호에 사용할까요?")
                .setPositiveButton("이름 사용") { _, _ -> confirm(desired) }
                .setNeutralButton("번호만 사용") { _, _ -> confirm(desired.copy(name = "")) }
                .setNegativeButton("취소", null).show()
        } else confirm(desired)
    }

    private fun confirm(desired: SosSetting) {
        if (!active()) {
            ui.toast("연결이 변경되었습니다. 워치 설정을 다시 열어주세요.")
            return
        }
        val before = original
        val delete = desired.number.isEmpty()
        val label = caller?.takeIf { !delete && phone() == desired.number }
        val message = if (delete) "워치에서 긴급 연락처를 삭제하고 SOS를 끌까요?" else {
            val lines = mutableListOf<String>()
            if (label != null && label != desired.name) lines.add("휴대폰 연락처  $label")
            when {
                desired.name == null -> lines.add("워치에는 번호만 저장됩니다.")
                desired.name.isNotEmpty() -> lines.add("워치 이름  " + desired.name)
                else -> lines.add("워치에는 이름 없이 번호만 저장됩니다.")
            }
            lines.add(desired.number)
            lines.joinToString("\n") + "\n\n이 연락처를 저장하고 SOS를 " + (if (desired.enabled) "켤까요?" else "끌까요?")
        }
        confirmation = AlertDialog.Builder(activity).setTitle("SOS 긴급 연락").setMessage(message)
            .setPositiveButton(if (delete) "번호 삭제" else "저장") { _, _ ->
                ui.saveContact(before, desired, label)
            }.setNegativeButton("취소", null).show()
    }
}
