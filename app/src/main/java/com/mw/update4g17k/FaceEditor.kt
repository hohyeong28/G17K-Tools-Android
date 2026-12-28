package com.mw.update4g17k

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.*
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.*
import android.widget.*
import java.io.File
import kotlin.math.*

/** Coordinates are in watch pixels regardless of phone density. */
internal class FaceCrop(width: Int, height: Int) {
    private val fit = 466f / min(width, height)
    private val w = width * fit
    private val h = height * fit
    var zoom = 1f
        private set
    var x = (466f - w) / 2
        private set
    var y = (466f - h) / 2
        private set

    fun place(z: Float, left: Float, top: Float) {
        zoom = z.coerceIn(1f, 4f)
        x = left.coerceIn(min(0f, 466f - w * zoom), 0f)
        y = top.coerceIn(min(0f, 466f - h * zoom), 0f)
    }

    fun move(dx: Float, dy: Float) = place(zoom, x + dx, y + dy)

    fun scale(z: Float, fx: Float, fy: Float) {
        val ratio = z.coerceIn(1f, 4f) / zoom
        place(z, fx + (x - fx) * ratio, fy + (y - fy) * ratio)
    }

    fun reset() = place(1f, (466f - w) / 2, (466f - h) / 2)
    val right get() = x + w * zoom
    val bottom get() = y + h * zoom
}

private fun loadPhoto(context: Context, uri: Uri): Bitmap {
    require(uri.scheme == "content")
    val resolver = context.contentResolver
    if (Build.VERSION.SDK_INT >= 28) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val size = info.size
            val ratio = min(1.0, min(3600.0 / max(size.width, size.height),
                sqrt(5000000.0 / size.width / size.height)))
            decoder.setTargetSize(max(1, (size.width * ratio).roundToInt()),
                max(1, (size.height * ratio).roundToInt()))
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }
    }
    // Android 6 needs a file path for EXIF. Remove the private copy immediately.
    val tmp = File.createTempFile("face", ".img", context.cacheDir)
    try {
        requireNotNull(resolver.openInputStream(uri)).use { input ->
            tmp.outputStream().use { output -> input.copyTo(output) }
        }
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(tmp.path, opts)
        require(opts.outWidth > 0 && opts.outHeight > 0)
        opts.inJustDecodeBounds = false
        while (max(opts.outWidth, opts.outHeight) / opts.inSampleSize.coerceAtLeast(1) > 2600) {
            opts.inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
        }
        val source = requireNotNull(BitmapFactory.decodeFile(tmp.path, opts))
        val orientation = runCatching {
            android.media.ExifInterface(tmp.path).getAttributeInt("Orientation", 1)
        }.getOrDefault(1)
        val m = Matrix()
        when (orientation) {
            2 -> m.setScale(-1f, 1f)
            3 -> m.setRotate(180f)
            4 -> m.setScale(1f, -1f)
            5, 7 -> { m.setRotate(if (orientation == 5) 90f else -90f); m.postScale(-1f, 1f) }
            6 -> m.setRotate(90f)
            8 -> m.setRotate(-90f)
            else -> return source
        }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, m, true)
    } finally {
        tmp.delete()
    }
}

internal class FaceEditor(activity: Activity, val address: String?, draft: Bundle?, private val pick: () -> Unit,
                          private val send: (Bitmap?, FaceStyle) -> Boolean, closed: () -> Unit) {
    private val app = activity.applicationContext
    private val density = activity.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).roundToInt()
    private val slider = SeekBar(activity).apply { max = 300; contentDescription = "사진 확대" }
    private val hint = TextView(activity).apply {
        gravity = Gravity.CENTER
        textSize = 14f
        setPadding(0, dp(8), 0, dp(4))
    }
    private val select = Button(activity).apply { text = "사진 선택"; setOnClickListener { pick() } }
    private val reset = Button(activity).apply { text = "위치 초기화" }
    private val initial = FaceStyle(draft?.getInt("position") ?: 0, draft?.getInt("color") ?: 0,
        draft?.getBoolean("steps", true) ?: true)
    private val preview = PhotoView(activity, initial) { slider.progress = ((it - 1) * 100).roundToInt() }
    private val dialog: AlertDialog
    private var uri: Uri? = null
    private var loading: Uri? = null
    private var generation = 0

    init {
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), 0)
            addView(preview, LinearLayout.LayoutParams(-1, dp(242)))
            addView(hint)
            addView(slider, LinearLayout.LayoutParams(-1, dp(44)))
            addView(LinearLayout(activity).apply {
                for (button in listOf(select, reset)) addView(button, LinearLayout.LayoutParams(0, -2, 1f))
            })
            fun row(title: String) = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(activity).apply { text = title; textSize = 14f }, dp(70), -2)
            }
            val placement = row("시간 위치")
            val choices = RadioGroup(activity).apply { orientation = LinearLayout.HORIZONTAL }
            listOf("상단", "중앙", "하단").forEachIndexed { index, name ->
                choices.addView(RadioButton(activity).apply {
                    id = View.generateViewId()
                    text = name
                    textSize = 14f
                    isChecked = initial.position == index
                    setOnClickListener { preview.change(preview.style.copy(position = index)) }
                }, RadioGroup.LayoutParams(0, -2, 1f))
            }
            placement.addView(choices, LinearLayout.LayoutParams(0, -2, 1f))
            addView(placement)
            val palette = row("시간 색상")
            val names = listOf("흰색", "노랑", "민트", "하늘색", "분홍", "주황")
            fun updateColors() {
                for (i in names.indices) {
                    val swatch = palette.getChildAt(i + 1) as TextView
                    swatch.isSelected = preview.style.colorIndex == i
                    swatch.text = if (swatch.isSelected) "✓" else ""
                }
            }
            names.forEachIndexed { index, name ->
                palette.addView(TextView(activity).apply {
                    contentDescription = name
                    gravity = Gravity.CENTER
                    textSize = 19f
                    setTextColor(0xff10283b.toInt())
                    val dot = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(FaceStyle.colors[index])
                        setStroke(dp(1), 0x55000000)
                    }
                    background = android.graphics.drawable.InsetDrawable(dot, dp(4))
                    isFocusable = true
                    setOnClickListener {
                        preview.change(preview.style.copy(colorIndex = index))
                        updateColors()
                    }
                }, LinearLayout.LayoutParams(0, dp(42), 1f))
            }
            updateColors()
            addView(palette)
            addView(CheckBox(activity).apply {
                text = "걸음 수 표시  (미리보기 예시 8,256)"
                textSize = 14f
                isChecked = initial.steps
                setOnCheckedChangeListener { _, checked -> preview.change(preview.style.copy(steps = checked)) }
            })
        }
        dialog = AlertDialog.Builder(activity).setTitle("나만의 워치 페이스")
            .setView(ScrollView(activity).apply { addView(panel) })
            .setNegativeButton("취소", null).setPositiveButton("워치로 전송", null).create()
        dialog.setOnDismissListener { generation++; closed() }
        dialog.show()
        dialog.getButton(-1).setOnClickListener { if (send(preview.snapshot(), preview.style)) dismiss() }
        reset.setOnClickListener { preview.reset() }
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) {
                if (user) preview.zoom(1 + value / 100f)
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
        refresh()
    }

    private fun refresh() {
        val busy = loading != null
        select.isEnabled = !busy
        dialog.getButton(-1).isEnabled = !busy
        reset.isEnabled = !busy && uri != null
        slider.visibility = if (uri == null) View.GONE else View.VISIBLE
        select.text = if (uri == null) "사진 선택" else "사진 변경"
        hint.text = when {
            busy -> "사진을 불러오는 중…"
            uri == null -> "사진을 선택하거나 기본 배경을 전송하세요."
            else -> "사진을 끌거나 두 손가락으로 확대하세요.\n원 안의 영역만 워치에 표시됩니다."
        }
    }

    fun load(value: Uri, position: FloatArray? = null) {
        val ticket = ++generation
        loading = value
        refresh()
        kotlin.concurrent.thread(name = "face-photo") {
            val bitmap = try { loadPhoto(app, value) } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (generation == ticket && dialog.isShowing) {
                    loading = null
                    if (bitmap != null) {
                        preview.replace(bitmap, position)
                        uri = value
                    } else Toast.makeText(app, "사진을 열 수 없습니다. 다른 사진을 선택하세요.", Toast.LENGTH_LONG).show()
                    refresh()
                }
            }
        }
    }

    fun draft() = Bundle().apply {
        putInt("position", preview.style.position)
        putInt("color", preview.style.colorIndex)
        putBoolean("steps", preview.style.steps)
        putString("address", address)
        putString("photo", (loading ?: uri)?.toString())
        if (loading == null) putFloatArray("crop", preview.position())
    }
    fun dismiss() = dialog.dismiss()
}

private class PhotoView(context: Context, initial: FaceStyle, val changed: (Float) -> Unit) : View(context) {
    private val fallback = GolfFace.background()
    var style = initial
        private set
    private var overlay = GolfFace.render(null, initial)
    fun change(next: FaceStyle) {
        style = next
        overlay = GolfFace.render(null, next)
        invalidate()
    }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var source: Bitmap? = null
    private var crop: FaceCrop? = null
    private val circle = Path().apply { addCircle(233f, 233f, 232f, Path.Direction.CW) }
    private val scale get() = min(width, height).coerceAtLeast(1) / 466f
    private val leftEdge get() = (width - 466f * scale) / 2
    private val topEdge get() = (height - 466f * scale) / 2
    private var lastX = 0f
    private var lastY = 0f
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            crop?.let {
                it.scale(it.zoom * detector.scaleFactor, (detector.focusX - leftEdge) / scale,
                    (detector.focusY - topEdge) / scale)
                changed(it.zoom)
                invalidate()
            }
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    fun replace(image: Bitmap, pos: FloatArray?) {
        source = image
        crop = FaceCrop(image.width, image.height).apply {
            if (pos?.size == 3) place(pos[0], pos[1], pos[2])
            changed(zoom)
        }
        invalidate()
    }

    fun position() = crop?.let { floatArrayOf(it.zoom, it.x, it.y) }
    fun zoom(value: Float) { crop?.scale(value, 233f, 233f); invalidate() }
    fun reset() { crop?.reset(); changed(1f); invalidate() }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val box = crop ?: return false
        if (e.actionMasked == MotionEvent.ACTION_DOWN) parent.requestDisallowInterceptTouchEvent(true)
        pinch.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (e.pointerCount == 1) {
                box.move((e.x - lastX) / scale, (e.y - lastY) / scale)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent.requestDisallowInterceptTouchEvent(false)
        }
        val index = if (e.actionMasked == MotionEvent.ACTION_POINTER_UP && e.actionIndex == 0) 1 else 0
        lastX = e.getX(index)
        lastY = e.getY(index)
        return true
    }

    private fun drawCrop(c: Canvas) {
        val box = crop ?: return
        c.drawColor(Color.BLACK)
        c.drawBitmap(requireNotNull(source), null, RectF(box.x, box.y, box.right, box.bottom), paint)
    }

    override fun onDraw(c: Canvas) {
        c.save()
        c.translate(leftEdge, topEdge)
        c.scale(scale, scale)
        c.clipPath(circle)
        if (source == null) c.drawBitmap(fallback, 0f, 0f, paint)
        else drawCrop(c)
        GolfFace.details(c, style, source != null)
        c.drawBitmap(overlay, 0f, 0f, paint)
        c.restore()
    }

    fun snapshot(): Bitmap? {
        if (source == null) return null
        val image = Bitmap.createBitmap(466, 466, Bitmap.Config.RGB_565)
        val c = Canvas(image)
        c.drawColor(Color.BLACK)
        c.clipPath(circle)
        drawCrop(c)
        return image
    }
}