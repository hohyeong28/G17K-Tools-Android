package com.mw.update4g17k

import android.app.Activity
import android.app.Dialog
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.*
import androidx.core.widget.doAfterTextChanged

internal fun Activity.clubDialog(directory: ClubDirectory, watch: Int): Dialog {
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val pad = (16 * resources.displayMetrics.density).toInt()
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad, pad, pad, pad / 2)
    }
    fun caption(value: String) = TextView(this).apply { text = value; textSize = 15f }
    root.addView(caption("골프장 목록").apply { textSize = 22f })
    val phone = directory.release
    if (watch != phone) {
        root.addView(caption(if (watch > phone) "워치가 더 최신입니다. 스마트폰 기준 목록입니다."
            else "스마트폰 기준 목록입니다. 워치에 없는 골프장이 포함될 수 있습니다."))
    }
    val query = EditText(this).apply {
        hint = "골프장 이름 검색"
        setSingleLine()
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
    }
    root.addView(query)
    val country = Spinner(this)
    val region = Spinner(this)
    fun Spinner.options(all: String, items: List<String>) {
        adapter = ArrayAdapter(this@clubDialog, android.R.layout.simple_spinner_item,
            listOf(all) + items).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        setSelection(0)
    }
    country.options("전체 국가", directory.countries)
    val filters = LinearLayout(this)
    fun addFilter(title: String, spinner: Spinner) {
        spinner.contentDescription = title
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(caption(title))
            addView(spinner, -1, pad * 3)
        }
        filters.addView(column, LinearLayout.LayoutParams(0, -2, 1f))
    }
    addFilter("국가", country)
    addFilter("지역", region)
    root.addView(filters)
    val counter = caption("")
    val reset = Button(this).apply { text = "초기화" }
    root.addView(LinearLayout(this).apply {
        addView(counter, LinearLayout.LayoutParams(0, -2, 1f))
        addView(reset)
    })
    var rows = emptyList<ClubRow>()
    val results = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = rows.getOrNull(position)?.id ?: AdapterView.INVALID_ROW_ID
        override fun isEnabled(position: Int) = false
        override fun areAllItemsEnabled() = false
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: layoutInflater.inflate(android.R.layout.simple_list_item_2, parent, false)
            val row = getItem(position)
            view.findViewById<TextView>(android.R.id.text1).text = row.name
            view.findViewById<TextView>(android.R.id.text2).text = row.location
            return view
        }
    }
    val list = ListView(this).apply { adapter = results }
    root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
    root.addView(Button(this).apply { text = "닫기"; setOnClickListener { dialog.dismiss() } })
    fun Spinner.filterValue() = if (selectedItemPosition > 0) selectedItem.toString() else ""
    fun refresh() {
        rows = directory.search(country.filterValue(), region.filterValue(), query.text.toString())
        counter.text = if (rows.isEmpty()) "검색 결과가 없습니다." else "검색 결과 " + rows.size + "개"
        results.notifyDataSetChanged()
        // In touch mode ListView can synchronously request the selected ID during layout sync.
        if (rows.isNotEmpty()) list.setSelection(0)
    }
    fun updateRegions() {
        val areas = directory.regions(country.filterValue())
        region.options("전체 지역", areas)
        region.isEnabled = areas.isNotEmpty()
        refresh()
    }
    fun listener(action: () -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onNothingSelected(parent: AdapterView<*>) = Unit
        override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) = action()
    }
    country.onItemSelectedListener = listener(::updateRegions)
    region.onItemSelectedListener = listener(::refresh)
    query.doAfterTextChanged { refresh() }
    reset.setOnClickListener { query.text.clear(); country.setSelection(0); updateRegions() }
    updateRegions()
    dialog.setContentView(root)
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
        WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    dialog.show()
    dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    return dialog
}
