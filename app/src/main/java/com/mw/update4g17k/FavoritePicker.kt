package com.mw.update4g17k

import android.app.AlertDialog
import android.content.DialogInterface
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import java.util.concurrent.Executors

/** A temporary, local address-book view. Only the explicitly selected rows leave this screen. */
internal class FavoritePicker(private val ui: WatchSettingsUi, existing: List<FavoriteEntry>) {
    private val activity = ui.activity
    private val current = existing.map { it.number }.toSet()
    private val selected = linkedMapOf<String, FavoriteEntry>()
    private val all = mutableListOf<FavoriteEntry>()
    private val visible = mutableListOf<FavoriteEntry>()
    private val search = EditText(activity)
    private val note = TextView(activity)
    private val adapter = object : BaseAdapter() {
        override fun getCount() = visible.size
        override fun getItem(position: Int) = visible[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun areAllItemsEnabled() = false
        override fun isEnabled(position: Int) = getItem(position).number !in current
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val entry = getItem(position)
            val box = recycled as? CheckedTextView ?: (activity.layoutInflater.inflate(
                android.R.layout.simple_list_item_multiple_choice, parent, false) as CheckedTextView).apply {
                isSingleLine = false
                maxLines = 3
                gravity = Gravity.CENTER_VERTICAL
            }
            box.text = entry.name + "\n" + entry.number
            box.isEnabled = isEnabled(position)
            box.isChecked = !box.isEnabled || entry.number in selected
            return box
        }
    }

    fun show(add: (List<FavoriteEntry>) -> Unit) {
        val list = ListView(activity).apply { adapter = this@FavoritePicker.adapter }
        val padding = (16 * activity.resources.displayMetrics.density).toInt()
        val contents = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, 0, padding, padding)
            search.hint = "이름 또는 전화번호 검색"
            search.isSingleLine = true
            addView(search)
            note.text = "연락처를 불러오는 중…"
            addView(note)
            addView(list, LinearLayout.LayoutParams(-1, -2, 1f))
        }
        val dialog = AlertDialog.Builder(activity).setTitle("주소록 선택")
            .setView(contents).setNegativeButton("취소", null)
            .setPositiveButton("추가") { _, _ -> add(selected.values.toList()) }.show()
        val ok = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        ok.isEnabled = false
        fun update() {
            val count = current.size + selected.size
            dialog.setTitle("주소록 선택  $count/" + FavoriteBook.MAX)
            ok.isEnabled = selected.isNotEmpty()
            ok.text = if (selected.isEmpty()) "추가" else "추가 (" + selected.size + ")"
            adapter.notifyDataSetChanged()
        }
        fun filter() {
            val query = search.text.toString().trim()
            val digits = query.filter { it.isDigit() }
            visible.clear()
            all.filterTo(visible) { entry ->
                entry.name.contains(query, true) || (digits.isNotEmpty() && entry.number.contains(digits))
            }
            note.text = if (visible.isEmpty()) "선택 가능한 연락처가 없습니다." else "이미 등록한 번호는 회색으로 표시됩니다."
            update()
        }
        search.doAfterTextChanged { filter() }
        list.setOnItemClickListener { _, _, index, _ ->
            val row = visible[index]
            if (row.number !in current && selected.remove(row.number) == null) {
                if (current.size + selected.size >= FavoriteBook.MAX) {
                    ui.toast("최대 50명까지 등록할 수 있습니다.")
                } else {
                    runCatching { FavoriteBook.entry(row.name, row.number) }
                        .onSuccess { selected[it.number] = it }
                        .onFailure { ui.toast("이름이 너무 깁니다. 더보기에서 한 명을 선택한 뒤 이름을 줄여 주세요.") }
                }
            }
            update()
        }
        val executor = Executors.newSingleThreadExecutor()
        dialog.setOnDismissListener { executor.shutdownNow() }
        val resolver = activity.applicationContext.contentResolver
        executor.execute {
            val result = runCatching {
                val contacts = linkedMapOf<String, FavoriteEntry>()
                val cursor = resolver.query(Phone.CONTENT_URI, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER),
                    null, null, Phone.DISPLAY_NAME + " ASC") ?: error("연락처 읽기 실패")
                cursor.use {
                    while (!Thread.currentThread().isInterrupted && it.moveToNext()) {
                        val number = runCatching {
                            normalizeWatchPhone(it.getString(1).orEmpty(), FavoriteBook.PHONE)
                        }.getOrNull() ?: continue
                        val name = it.getString(0).orEmpty().trim().ifBlank { number }
                        if (number !in contacts) contacts[number] = FavoriteEntry(name, number)
                    }
                }
                contacts.values
            }
            activity.runOnUiThread {
                if (ui.alive && dialog.isShowing) {
                    result.onSuccess { all.addAll(it); filter() }
                        .onFailure { note.text = "주소록을 읽을 수 없습니다. 연락처 권한을 확인하세요." }
                }
            }
        }
        // A recreated Activity can drop the dialog without calling its dismissal listener.
        executor.shutdown()
    }
}
