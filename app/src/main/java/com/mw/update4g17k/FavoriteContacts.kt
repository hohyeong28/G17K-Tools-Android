package com.mw.update4g17k

import android.app.AlertDialog
import android.content.DialogInterface
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.*

internal class FavoriteContacts(private val ui: WatchSettingsUi) {
    companion object {
        fun lastCount(context: android.content.Context, address: String): Int? = runCatching {
            FavoriteHistory(context.noBackupFilesDir, address).last()?.size
        }.getOrNull()
    }

    private val activity = ui.activity
    private val history = FavoriteHistory(activity.noBackupFilesDir, ui.address)
    private val rows = mutableListOf<FavoriteEntry>()
    private val note = TextView(activity).apply { textSize = 14f }
    private lateinit var dialog: AlertDialog
    private val list = ListView(activity)
    private val adapter = object : ArrayAdapter<FavoriteEntry>(activity, android.R.layout.simple_list_item_2, rows) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val item = rows[position]
            val row = convertView ?: activity.layoutInflater.inflate(android.R.layout.simple_list_item_2, parent, false)
            row.findViewById<TextView>(android.R.id.text1).text = (position + 1).toString() + ". " + item.name
            row.findViewById<TextView>(android.R.id.text2).text = item.number
            return row
        }
    }
    private fun dp(n: Int) = (activity.resources.displayMetrics.density * n).toInt()
    private fun column() = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(8), dp(18), dp(6))
    }
    private fun button(label: String, click: () -> Unit) = Button(activity).apply {
        text = label
        isAllCaps = false
        setOnClickListener { click() }
    }

    fun show() {
        var info = ""
        runCatching {
            val retry = history.unfinished()
            val last = history.last()
            rows.addAll(retry ?: last.orEmpty())
            info = when {
                retry != null -> "전송이 끝나지 않은 목록입니다. 확인 후 다시 전송하세요."
                last != null -> "이 휴대폰에서 마지막으로 전송한 목록입니다. 워치와 다를 수 있습니다."
                else -> "전송하면 워치에 저장된 연락처 전체가 교체됩니다."
            }
        }.onFailure { info = "전송 기록을 읽지 못했습니다. 더보기에서 휴대폰 기록을 지울 수 있습니다." }
        val header = column().apply {
            addView(note)
            addView(LinearLayout(activity).apply {
                addView(button("주소록 선택") { chooseMany() }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(button("직접 입력") { edit() }, LinearLayout.LayoutParams(0, -2, 1f))
            })
            addView(TextView(activity).apply { text = "목록에서 이름을 누르면 수정, 순서 변경, 삭제가 가능합니다." })
        }
        list.addHeaderView(header, null, false)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            val i = position - list.headerViewsCount
            if (i in rows.indices) edit(i, rows[i].name, rows[i].number)
        }
        dialog = AlertDialog.Builder(activity).setView(list)
            .setNeutralButton("더보기", null).setNegativeButton("닫기", null)
            .setPositiveButton("워치에 전송", null).create()
        refresh(info)
        dialog.show()
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener { options() }
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener { send() }
    }

    private fun refresh(message: String = "수정한 목록을 워치에 전송하세요.") {
        dialog.setTitle("자주 사용하는 연락처  " + rows.size + "/" + FavoriteBook.MAX)
        note.text = message
        adapter.notifyDataSetChanged()
    }

    private fun options() {
        val last = runCatching { history.last() }.getOrNull()
        val retry = runCatching { history.unfinished() }.getOrNull()
        val items = mutableListOf<Pair<String, () -> Unit>>()
        items.add("주소록에서 한 명 선택" to { chooseOne() })
        if (retry != null) items.add("미완료 목록 불러오기 (" + retry.size + "명)" to { load(retry) })
        if (last != null) items.add("마지막 전송 목록 불러오기 (" + last.size + "명)" to { load(last) })
        items.add("편집 목록 전체 비우기" to { load(emptyList()) })
        items.add("휴대폰 전송 기록 삭제" to {
            AlertDialog.Builder(activity).setTitle("전송 기록 삭제")
                .setMessage("이 워치에 대한 휴대폰의 전송 기록과 편집 목록을 지웁니다. 워치 연락처는 유지됩니다.")
                .setNegativeButton("취소", null).setPositiveButton("삭제") { _, _ ->
                    runCatching { history.forget() }.onSuccess {
                        rows.clear()
                        refresh("휴대폰의 전송 기록을 삭제했습니다.")
                    }.onFailure { ui.toast("전송 기록을 삭제하지 못했습니다.") }
                }.show()
            Unit
        })
        AlertDialog.Builder(activity).setTitle("연락처 관리")
            .setItems(items.map { it.first }.toTypedArray()) { _, index -> items[index].second() }.show()
    }

    private fun load(replacement: List<FavoriteEntry>) {
        AlertDialog.Builder(activity).setTitle("편집 목록 변경")
            .setMessage("현재 편집 목록을 교체합니다. 워치에는 전송을 누른 뒤에 반영됩니다.")
            .setNegativeButton("취소", null).setPositiveButton("확인") { _, _ ->
                rows.clear()
                rows.addAll(replacement)
                refresh()
            }.show()
    }

    private fun canAdd(): Boolean {
        if (rows.size < FavoriteBook.MAX) return true
        ui.toast("최대 50명까지 등록할 수 있습니다.")
        return false
    }

    private fun chooseOne() {
        if (!canAdd()) return
        ui.pickPhone { name, number ->
            if (ui.alive && dialog.isShowing) edit(-1, name, number)
        }
    }

    private fun chooseMany() {
        if (!canAdd()) return
        ui.requestContacts { granted ->
            if (ui.alive && dialog.isShowing) {
                if (granted) {
                    FavoritePicker(ui, rows.toList()).show { picked ->
                        if (dialog.isShowing) {
                            rows.addAll(picked)
                            refresh()
                        }
                    }
                } else {
                    AlertDialog.Builder(activity).setTitle("연락처 접근 권한")
                        .setMessage("여러 명을 선택하려면 연락처 권한이 필요합니다. 한 명씩 선택하거나 직접 입력할 수 있습니다.")
                        .setNegativeButton("취소", null).setPositiveButton("한 명 선택") { _, _ -> chooseOne() }.show()
                }
            }
        }
    }

    private fun edit(index: Int = -1, initialName: String = "", initialNumber: String = "") {
        val adding = index < 0
        if (adding && !canAdd()) return
        fun field(label: String, value: String, type: Int) = EditText(activity).apply {
            hint = label
            isSingleLine = true
            inputType = type
            setText(value)
        }
        val name = field("이름", initialName, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME)
        val phone = field("전화번호", initialNumber, InputType.TYPE_CLASS_PHONE)
        val count = rows.size + if (adding) 1 else 0
        val order = field("순서", (if (adding) count else index + 1).toString(), InputType.TYPE_CLASS_NUMBER)
        val fields = column().apply {
            addView(name)
            addView(TextView(activity).apply { text = "이름 최대 24바이트 (한글 8자)" })
            addView(phone)
            addView(TextView(activity).apply { text = "표시 순서 (1~$count)" })
            addView(order)
        }
        val builder = AlertDialog.Builder(activity).setTitle(if (adding) "연락처 추가" else "연락처 수정")
            .setView(ScrollView(activity).apply { addView(fields) })
            .setNegativeButton("취소", null).setPositiveButton("적용", null)
        if (!adding) builder.setNeutralButton("목록에서 삭제") { _, _ -> rows.removeAt(index); refresh() }
        val editor = builder.show()
        editor.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val item = runCatching { FavoriteBook.entry(name.text.toString(), phone.text.toString()) }
                .getOrElse {
                    ui.toast(if (it is IllegalArgumentException) it.message ?: "입력값을 확인하세요." else "이름을 확인하세요.")
                    return@setOnClickListener
                }
            if (rows.indices.any { it != index && rows[it].number == item.number }) {
                phone.error = "이미 목록에 있는 번호입니다."
                return@setOnClickListener
            }
            val pos = order.text.toString().toIntOrNull() ?: 0
            if (pos !in 1..count) {
                order.error = "1~$count 사이의 숫자를 입력하세요."
                return@setOnClickListener
            }
            if (!adding) rows.removeAt(index)
            rows.add(pos - 1, item)
            editor.dismiss()
            refresh()
            list.setSelection(pos)
        }
    }

    private fun send() {
        val snapshot = rows.toList()
        val clear = snapshot.isEmpty()
        val detail = if (clear) "워치의 자주 사용하는 연락처를 모두 삭제합니다." else
            "기존 워치 연락처 전체를 선택한 " + snapshot.size + "명으로 교체합니다."
        AlertDialog.Builder(activity).setTitle(if (clear) "워치 연락처 전체 삭제" else "워치 연락처 전송")
            .setMessage("$detail\n\n전송 중 연결이 끊기면 목록이 일부만 남을 수 있습니다. 재전송을 위해 이 휴대폰에 목록을 보관합니다.")
            .setNegativeButton("취소", null).setPositiveButton(if (clear) "전체 삭제" else "전송") { _, _ ->
                ui.run("연락처 전송 중…", { io ->
                    history.transfer(snapshot) { io.replaceContacts(it) }
                }, {
                    if (dialog.isShowing) {
                        val label = if (clear) "전체 삭제 요청" else "연락처 " + snapshot.size + "명"
                        refresh("$label 전송 완료. 실제 목록은 워치에서 확인하세요.")
                        list.setSelection(0)
                        ui.toast("$label 전송 완료")
                    }
                })
            }.show()
    }
}
