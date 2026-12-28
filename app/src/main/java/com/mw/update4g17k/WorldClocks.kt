package com.mw.update4g17k

import android.app.AlertDialog
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import java.util.Collections

internal class WorldClocks(private val ui: WatchSettingsUi) {
    private val activity = ui.activity
    private val context = activity.applicationContext
    private val address = ui.address
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density + 0.5f).toInt()
    private fun column() = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(6), dp(16), dp(8))
    }
    private fun button(caption: String, action: () -> Unit) = Button(activity).apply {
        text = caption
        minHeight = dp(48)
        isAllCaps = false
        setOnClickListener { action() }
    }
    private fun label(caption: String, size: Float = 14f) = TextView(activity).apply {
        text = caption
        textSize = size
        setPadding(dp(4), dp(4), dp(4), dp(4))
    }

    fun show() {
        ui.run("워치에서 도시 목록을 불러오고 있습니다.", {
            WorldClockSync.load(context, address, it)
        }) { entries -> if (ui.alive) edit(entries) }
    }

    private fun edit(initial: List<ClockEntry>) {
        val rows = initial.toMutableList()
        val content = column()
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        content.addView(label("도시를 추가하거나 표시 순서를 바꾼 후 저장하세요."))
        content.addView(list)
        val dialog = AlertDialog.Builder(activity).setTitle("세계시계")
            .setView(ScrollView(activity).apply { addView(content) })
            .setNegativeButton("취소", null)
            .setNeutralButton("다시 불러오기", null)
            .setPositiveButton("저장", null).create()
        dialog.show()
        val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val reload = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        fun weight() = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        fun render() {
            dialog.setTitle("세계시계  ${rows.size}/$WORLD_LIMIT")
            save.isEnabled = rows != initial
            list.removeAllViews()
            if (rows.isEmpty()) list.addView(label("등록된 도시가 없습니다.", 16f))
            rows.forEachIndexed { i, entry ->
                val city = entry.current(System.currentTimeMillis())
                val info = LinearLayout(activity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(10), 0, 0)
                    addView(label(city.name, 18f).apply { setTypeface(null, Typeface.BOLD) }, weight())
                    addView(TextClock(activity).apply {
                        timeZone = when {
                            city.local -> null
                            entry.place != null -> entry.place.zoneId
                            else -> offsetText(city.offset).replace("UTC", "GMT")
                        }
                        format12Hour = "HH:mm"
                        format24Hour = "HH:mm"
                        textSize = 18f
                        setPadding(dp(4), 0, dp(6), 0)
                    })
                }
                list.addView(info)
                val subtitle = when {
                    city.local -> "워치 현지 시간"
                    entry.place != null -> entry.place.country.substringBefore(' ') + "   " + offsetText(city.offset)
                    else -> offsetText(city.offset) + "  ·  고정 시차"
                }
                list.addView(label(subtitle))
                fun move(to: Int) { Collections.swap(rows, i, to); render() }
                list.addView(LinearLayout(activity).apply {
                    addView(button("↑") { move(i - 1) }.apply {
                        contentDescription = "${city.name} 위로"
                        isEnabled = i > 0
                    }, weight())
                    addView(button("↓") { move(i + 1) }.apply {
                        contentDescription = "${city.name} 아래로"
                        isEnabled = i < rows.lastIndex
                    }, weight())
                    addView(button("삭제") { rows.removeAt(i); render() }.apply {
                        contentDescription = "${city.name} 삭제"
                    }, weight())
                })
            }
            list.addView(button("＋ 도시 추가") {
                pick(rows) { place ->
                    rows.add(ClockEntry(place.city(System.currentTimeMillis()), place))
                    render()
                }
            }.apply { isEnabled = rows.size < WORLD_LIMIT })
        }
        render()
        reload.setOnClickListener {
            fun read() { dialog.dismiss(); show() }
            if (rows == initial) read() else AlertDialog.Builder(activity)
                .setMessage("저장하지 않은 변경을 취소하고 워치의 도시 목록을 다시 불러올까요?")
                .setNegativeButton("취소", null)
                .setPositiveButton("불러오기") { _, _ -> read() }.show()
        }
        save.setOnClickListener {
            val edited = rows.toList()
            ui.run("세계시계를 저장하고 확인하는 중입니다.", {
                WorldClockSync.save(context, address, it, initial, edited)
            }) {
                dialog.dismiss()
                ui.toast("워치의 세계시계 ${edited.size}개를 확인했습니다.")
            }
        }
    }

    private fun pick(current: List<ClockEntry>, select: (ClockPlace) -> Unit) {
        val body = column()
        val search = EditText(activity).apply {
            hint = "도시 또는 국가 검색"
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine()
        }
        body.addView(search)
        val list = ListView(activity)
        val empty = label("검색 결과가 없습니다.")
        body.addView(empty)
        body.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(340)))
        list.emptyView = empty
        val options = clockPlaces.filter { place ->
            current.none {
                it.city.name.equals(place.name, true) || it.city.name.equals(place.english, true)
            }
        }
        var filtered = options
        val adapter = ArrayAdapter<String>(activity, android.R.layout.simple_list_item_1)
        list.adapter = adapter
        fun filter(text: String) {
            filtered = options.filter { it.matches(text) }
            val now = System.currentTimeMillis()
            adapter.clear()
            adapter.addAll(filtered.map { place ->
                "${place.name}  ${place.english}\n${place.country.substringBefore(' ')}  ·  ${offsetText(place.offsetAt(now))}"
            })
            list.setSelection(0)
        }
        filter("")
        search.doAfterTextChanged { filter(it?.toString().orEmpty()) }
        val chooser = AlertDialog.Builder(activity).setTitle("도시 추가")
            .setView(body).setNegativeButton("취소", null).show()
        list.setOnItemClickListener { _, _, pos, _ ->
            val selected = filtered.getOrNull(pos) ?: return@setOnItemClickListener
            chooser.dismiss()
            select(selected)
        }
    }
}
