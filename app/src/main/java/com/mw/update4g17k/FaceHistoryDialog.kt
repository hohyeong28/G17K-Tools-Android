package com.mw.update4g17k

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.graphics.drawable.GradientDrawable
import android.util.LruCache
import java.util.concurrent.Executors
import android.widget.*
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.Date
import kotlin.concurrent.thread

internal class FaceHistoryDialog(private val host: Activity, private val store: FaceHistory,
    private val address: String?, private val create: () -> Unit, private val send: (SavedFace, Bitmap?) -> Boolean,
    closed: () -> Unit) {
    private fun dp(n: Int) = (host.resources.displayMetrics.density * n).toInt()
    private val body = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(12), dp(12), dp(8))
    }
    private val scroll = ScrollView(host).apply { addView(body) }
    private val panel = FrameLayout(host).apply { addView(scroll) }
    private val dialog = AlertDialog.Builder(host).setTitle("나만의 워치 페이스")
        .setView(panel)
        .setNegativeButton("닫기", null).create()
    private var generation = 0
    private val date = SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.KOREA)
    private fun label(value: String) = TextView(host).apply {
        text = value
        gravity = Gravity.CENTER
        setPadding(0, dp(6), 0, dp(8))
    }
    private fun button(value: String, action: () -> Unit) = Button(host).apply {
        text = value
        setOnClickListener { action() }
    }
    private fun decode(data: ByteArray) = requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size))
    private fun <T> load(work: () -> T, done: (T) -> Unit) {
        val token = ++generation
        panel.removeAllViews()
        panel.addView(scroll)
        scroll.scrollTo(0, 0)
        body.removeAllViews()
        body.addView(ProgressBar(host))
        thread(name = "face-history") {
            val result = runCatching(work)
            host.runOnUiThread {
                if (!dialog.isShowing || token != generation) return@runOnUiThread
                body.removeAllViews()
                result.onSuccess(done).onFailure {
                    body.addView(label("히스토리를 처리하지 못했습니다."))
                    body.addView(button("목록으로") { list() })
                }
            }
        }
    }
    private val images = Executors.newSingleThreadExecutor()
    private val cache = LruCache<String, Bitmap>(24)
    private val shortDate = SimpleDateFormat("MM/dd", Locale.KOREA)
    private var slots: FaceSlots? = null
    private var connected = false
    private var request = 0
    private val status = label("워치 등록 현황  ·  연결 필요")
    private val grid = GridView(host).apply {
        numColumns = 3
        setOnItemClickListener { _, _, position, _ ->
            detail(getItemAtPosition(position) as FaceEntry)
        }
    }
    private val catalog = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(8), dp(12), dp(6))
        addView(button("＋ 새로 만들기") { dismiss(); create() })
        addView(status)
        addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun redrawStatus(message: String) {
        status.text = "워치 등록 현황  $message"
        (grid.adapter as? BaseAdapter)?.notifyDataSetChanged()
    }

    fun connectionChanged(current: String?) {
        val ready = current != null && current == address
        if (ready == connected) return
        connected = ready
        val token = ++request
        slots = null
        if (!ready) {
            redrawStatus("·  연결 필요")
            return
        }
        redrawStatus("·  조회 중…")
        thread(name = "face-slots") {
            val result = runCatching {
                UpdaterBleService.withWatch { device, io ->
                    check(device == current)
                    FaceSlots(io.readFaceIds())
                }
            }
            host.runOnUiThread {
                if (!dialog.isShowing || request != token) return@runOnUiThread
                slots = result.getOrNull()
                redrawStatus(slots?.let { "${it.count} / ${FaceSlots.LIMIT}" } ?: "·  조회 실패")
            }
        }
    }

    private inner class Cell : FrameLayout(host) {
        val image = ImageView(host)
        val caption = label("")
        val tick = TextView(host).apply {
            text = "✓"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xff128342.toInt())
                setStroke(dp(1), android.graphics.Color.WHITE)
            }
        }
        init {
            addView(image, LayoutParams(-1, dp(88), Gravity.TOP))
            addView(caption, LayoutParams(-1, -2, Gravity.BOTTOM).apply { topMargin = dp(88) })
            addView(tick, LayoutParams(dp(26), dp(26), Gravity.TOP or Gravity.END))
        }
    }

    private inner class Faces(val entries: List<FaceEntry>) : BaseAdapter() {
        override fun getCount() = entries.size
        override fun getItem(position: Int) = entries[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val cell = recycled as? Cell ?: Cell()
            val entry = entries[position]
            val registered = slots?.contains(entry) == true
            cell.tick.visibility = if (registered) View.VISIBLE else View.GONE
            cell.caption.text = shortDate.format(Date(entry.time))
            cell.contentDescription = date.format(Date(entry.time)) + " 워치 페이스" +
                if (registered) " 워치 등록됨" else ""
            val key = entry.key
            if (cell.tag != key) {
                cell.tag = key
                val image = cache.get(key)
                cell.image.setImageBitmap(image)
                if (image == null && !images.isShutdown) images.execute {
                    val thumb = runCatching { decode(store.read(key, false).preview) }.getOrNull()
                    host.runOnUiThread {
                        if (dialog.isShowing && thumb != null) {
                            cache.put(key, thumb)
                            if (cell.tag == key) cell.image.setImageBitmap(thumb)
                        }
                    }
                }
            }
            return cell
        }
    }

    private fun list() {
        dialog.setTitle("나만의 워치 페이스")
        dialog.getButton(-2).text = "닫기"
        dialog.getButton(-2).setOnClickListener { dismiss() }
        load({ store.list() }) { entries ->
            panel.removeAllViews()
            while (catalog.childCount > 3) catalog.removeViewAt(3)
            grid.adapter = Faces(entries)
            grid.visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
            if (entries.isEmpty()) catalog.addView(label("워치에 등록된 페이스가 여기에 저장됩니다."))
            val height = if (entries.isEmpty()) -2 else dp(minOf(112 + 125 * minOf(3, (entries.size + 2) / 3), (host.resources.configuration.screenHeightDp - 180).coerceAtLeast(200)))
            panel.addView(catalog, FrameLayout.LayoutParams(-1, height))
        }
    }

    private fun detail(item: FaceEntry) {
        dialog.setTitle("워치 페이스 미리보기")
        dialog.getButton(-2).text = "취소"
        dialog.getButton(-2).setOnClickListener { list() }
        load({
            val face = store.read(item.key)
            val photo = face.photo?.let {
                val image = decode(it)
                require(image.width == GolfFace.SIZE && image.height == GolfFace.SIZE)
                image.copy(Bitmap.Config.RGB_565, true)
            }
            val bg = photo?.copy(Bitmap.Config.RGB_565, true) ?: GolfFace.background()
            GolfFace.decorate(bg, face.style, photo != null)
            Triple(face, photo, GolfFace.render(bg, face.style))
        }) { (face, photo, image) ->
            body.addView(ImageView(host).apply { setImageBitmap(image) }, -1, dp(250))
            body.addView(label("마지막 전송  " + date.format(Date(face.time))))
            body.addView(button("워치로 전송") { if (send(face, photo)) dismiss() })
            body.addView(button("삭제") {
                body.removeAllViews()
                body.addView(label("이 페이스를 스마트폰 히스토리에서 삭제할까요?\n워치에 등록된 페이스는 유지됩니다."))
                body.addView(button("삭제 확인") { load({ store.delete(face.key) }) { list() } })
                dialog.getButton(-2).setOnClickListener { detail(item) }
            })
        }
    }
    fun dismiss() = dialog.dismiss()
    init {
        dialog.setOnDismissListener { images.shutdownNow(); closed() }
        dialog.show()
        connectionChanged(address)
        list()
    }
}
