package com.mw.update4g17k

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import com.sifli.ezip.sifliEzipUtil
import com.szabh.smable3.watchface.*

import java.io.ByteArrayOutputStream
import java.util.Calendar

internal data class FaceStyle(val position: Int = 0, val colorIndex: Int = 0, val steps: Boolean = true) {
    companion object {
        val colors = listOf(0xffffffff, 0xffffd54f, 0xff78ffcc, 0xff76d8ff, 0xffff99bd, 0xffff9255).map { it.toInt() }
    }
    val color get() = colors[colorIndex]
    val top get() = when (position) { 0 -> 108; 1 -> 175; else -> 242 }
    val dateTop get() = top + 116
    val stepTop get() = if (position == 2) 84 else 342
}

/** Only previews contain sample numbers. The watch renders live values. */
internal object GolfFace {
    const val SIZE = 466
    private const val THUMB = 280 // SDK round SiFli example
    private const val DIGIT_W = 72
    private const val DIGIT_H = 116
    private const val STEP_W = 24
    private const val STEP_H = 40
    private const val DATE_H = 36
    private const val DATE_X = 151
    private const val WEEK_X = 255
    // G17K uses digits 0..9, separator, then Monday through Sunday.
    private val labels = (0..9).map { it.toString() } + "." +
        listOf("(월)", "(화)", "(수)", "(목)", "(금)", "(토)", "(일)")

    private fun labelWidth(index: Int) = when (index) {
        in 0..9 -> 20
        10 -> 12
        else -> 60
    }

    internal fun calendarIndices(now: Calendar): IntArray {
        val m = now.get(Calendar.MONTH) + 1
        val d = now.get(Calendar.DAY_OF_MONTH)
        val weekday = (now.get(Calendar.DAY_OF_WEEK) + 5) % 7
        return intArrayOf(m / 10, m % 10, 10, d / 10, d % 10, 11 + weekday)
    }

    private fun label(index: Int, style: FaceStyle): Bitmap {
        val width = labelWidth(index)
        val image = Bitmap.createBitmap(width, DATE_H, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = style.color
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = if (index < 11) 30f else 26f
            textLocale = java.util.Locale.KOREAN
            textScaleX = minOf(1f, (width - 1) / measureText(labels[index]))
        }
        Canvas(image).drawText(labels[index], width / 2f, 28f, paint)
        return image
    }

    private const val HOURS = 73
    private const val MINUTES = SIZE - HOURS - 2 * DIGIT_W

    fun background(): Bitmap {
        // WFB stores the exact panel dimensions.
        val image = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.RGB_565)
        val c = Canvas(image)
        c.drawColor(0xff000000.toInt())
        c.clipPath(Path().apply { addCircle(233f, 233f, 232f, Path.Direction.CW) })
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, 340f,
            intArrayOf(0xff061628.toInt(), 0xff133451.toInt(), 0xff426779.toInt(), 0xfff2ae79.toInt()),
            floatArrayOf(0f, .58f, .76f, 1f), Shader.TileMode.CLAMP)
        c.drawPaint(p)
        p.shader = null
        p.color = 0xffffdaa2.toInt()
        c.drawCircle(152f, 291f, 34f, p)
        fun hill(color: Int, start: Float, draw: Path.() -> Unit) {
            p.color = color
            val path = Path().apply {
                moveTo(0f, start)
                draw()
                lineTo(466f, 466f)
                lineTo(0f, 466f)
                close()
            }
            c.drawPath(path, p)
        }
        hill(0xff355960.toInt(), 255f) {
            cubicTo(94f, 255f, 143f, 355f, 268f, 295f)
            quadTo(399f, 238f, 466f, 265f)
        }
        hill(0xff174647.toInt(), 287f) {
            cubicTo(116f, 271f, 230f, 374f, 466f, 293f)
        }
        hill(0xff47946e.toInt(), 370f) {
            cubicTo(163f, 390f, 248f, 292f, 466f, 348f)
        }
        hill(0xff103a39.toInt(), 331f) {
            cubicTo(154f, 335f, 251f, 408f, 466f, 368f)
        }
        hill(0xff09262d.toInt(), 430f) {
            cubicTo(229f, 444f, 306f, 380f, 466f, 384f)
        }
        p.color = 0xff97d495.toInt()
        c.drawOval(263f, 341f, 368f, 350f, p)
        p.color = 0xffffffff.toInt()
        p.strokeWidth = 3f
        c.drawLine(313f, 345f, 313f, 265f, p)
        p.color = 0xffff684b.toInt()
        c.drawPath(Path().apply {
            moveTo(314f, 265f); lineTo(354f, 277f); lineTo(314f, 289f); close()
        }, p)
        repeat(60) { tick ->
            val major = tick % 5 == 0
            p.color = if (major) 0xff8fffd0.toInt() else 0x88e2fffa.toInt()
            p.strokeWidth = if (major) 4f else 2f
            c.drawLine(233f, 13f, 233f, if (major) 27f else 19f, p)
            c.rotate(6f, 233f, 233f)
        }
        return image
    }

    private fun digit(n: Int, style: FaceStyle, small: Boolean = false): Bitmap {
        val w = if (small) STEP_W else DIGIT_W
        val image = Bitmap.createBitmap(w, if (small) STEP_H else DIGIT_H, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (small) android.graphics.Color.WHITE else style.color
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = if (small) 36f else 108f
        }
        Canvas(image).drawText(n.toString(), w / 2f, if (small) 33f else 97f, paint)
        return image
    }

    // Shared by the editor and the final background. Never bake in the actual numbers.
    fun details(c: Canvas, style: FaceStyle, photo: Boolean) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val top = style.top.toFloat()
        if (photo || style.position != 0) {
            p.shader = LinearGradient(0f, top - 65f, 0f, top + 182f,
                intArrayOf(0, 0x80000000.toInt(), 0x80000000.toInt(), 0),
                floatArrayOf(0f, .33f, .65f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, 466f, 466f, p)
            p.shader = null
        }
        p.color = style.color
        c.drawCircle(233f, top + 39f, 8f, p)
        c.drawCircle(233f, top + 77f, 8f, p)
        p.color = 0xb0101d2a.toInt()
        val dateY = style.dateTop.toFloat()
        c.drawRoundRect(139f, dateY - 3, 327f, dateY + DATE_H + 3, 21f, 21f, p)
        if (style.steps) {
            val y = style.stepTop.toFloat()
            p.color = 0xb0101d2a.toInt()
            c.drawRoundRect(130f, y - 9, 336f, y + 49, 29f, 29f, p)
            p.color = style.color
            // A pair of footprints left of the centered step counter.
            c.save()
            c.translate(157f, y + 20)
            for (side in listOf(-1, 1)) {
                c.save()
                c.translate(side * 7f, -side * 5f)
                c.rotate(side * 12f)
                c.drawOval(-5f, -12f, 5f, 3f, p)
                c.drawOval(-4f, 5f, 4f, 12f, p)
                c.restore()
            }
            c.restore()
        }
    }

    fun render(bg: Bitmap?, style: FaceStyle, now: Calendar = Calendar.getInstance()): Bitmap {
        val preview = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(preview)
        canvas.clipPath(Path().apply { addCircle(233f, 233f, 232f, Path.Direction.CW) })
        if (bg != null) canvas.drawBitmap(bg, 0f, 0f, null)
        fun pair(value: Int, x: Int) {
            canvas.drawBitmap(digit(value / 10, style), x.toFloat(), style.top.toFloat(), null)
            canvas.drawBitmap(digit(value % 10, style), (x + DIGIT_W).toFloat(), style.top.toFloat(), null)
        }
        pair(now.get(Calendar.HOUR_OF_DAY), HOURS)
        pair(now.get(Calendar.MINUTE), MINUTES)
        var leftDate = DATE_X
        for (index in calendarIndices(now)) {
            if (index >= 11) leftDate = WEEK_X
            canvas.drawBitmap(label(index, style), leftDate.toFloat(), style.dateTop.toFloat(), null)
            leftDate += labelWidth(index)
        }
        if (style.steps) {
            val sample = "8256"
            val left = (SIZE - STEP_W * sample.length) / 2 + 12
            sample.forEachIndexed { i, n ->
                canvas.drawBitmap(digit(n - '0', style, true), (left + i * STEP_W).toFloat(), style.stepTop.toFloat(), null)
            }
        }
        return preview
    }

    private fun encode(image: Bitmap, alpha: Boolean): ByteArray {
        val png = ByteArrayOutputStream()
        check(image.compress(Bitmap.CompressFormat.PNG, 100, png)) { "PNG 변환 실패" }
        val data = sifliEzipUtil.pngToEzip(png.toByteArray(), if (alpha) "rgb565a" else "rgb565", 0, 1, 0)
        check(data != null && data.isNotEmpty()) { "워치 이미지 변환 실패" }
        return ezipPayload(data, image.width, image.height, alpha)
    }

    // SDK bin=1 prepends an LVGL descriptor. WFB has its own descriptors and
    // expects the big-endian EZIP byte count at the start of each resource.
    internal fun ezipPayload(data: ByteArray, width: Int, height: Int, alpha: Boolean): ByteArray {
        val input = java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.BIG_ENDIAN)
        val start = when {
            data.size >= 20 && input.getInt(0) == data.size -> 0
            data.size >= 24 && input.getInt(4) == data.size - 4 -> 4
            else -> error("EZIP 이미지 길이가 일치하지 않습니다.")
        }
        val format = input.getInt(start + 4)
        check(format == 0x4c182000 || (!alpha && format == 0x48102000)) {
            "지원하지 않는 EZIP 이미지 형식입니다."
        }
        check(input.getShort(start + 8).toInt() == width && input.getShort(start + 10).toInt() == height) {
            "EZIP 이미지 해상도가 일치하지 않습니다."
        }
        return if (start == 0) data else data.copyOfRange(start, data.size)
    }

    // G17K cd_watchface_header_t, cd_watchface_element_t and cd_wf_resource_dsc_t.
    internal fun pack(id: Int, thumb: ByteArray, bg: ByteArray, digits: Array<ByteArray>,
                      calendar: Array<ByteArray>, style: FaceStyle = FaceStyle(steps = false), steps: Array<ByteArray> = emptyArray()): ByteArray {
        require(id > 100 && digits.size == 10)
        require(steps.size == if (style.steps) 10 else 0)
        require(calendar.size == labels.size)
        val calendarStart = 12 + steps.size
        val images = listOf(thumb, bg) + digits + steps + calendar
        fun element(type: Byte, start: Int, x: Int = 0, flag: Int = 0) =
            WatchFaceElement(type = type, align = 1, resDescIndex = start,
                resDescCount = if (flag == 0) 1 else 10, xOffset = x, yOffset = if (flag == 0) 0 else style.top,
                timeDigitData = WatchFaceElement.TimeDigitData(flag = flag.toByte()))
                .toByteArray().also { it[10] = 1 } // one resource group
        val elements = mutableListOf(element(0, 0), element(1, 1),
            element(6, 2, HOURS, 1), element(6, 2, MINUTES, 2))
        if (style.steps) {
            // CD_WF_ELEMENT_STEP_DIGIT with LV_ALIGN_TOP_MID and one group of digits 0..9.
            elements.add(WatchFaceElement(type = 0x0e, align = 2, resDescIndex = 12,
                resDescCount = 10, xOffset = 12, yOffset = style.stepTop)
                .toByteArray().also { it[10] = 1 })
        }
        // CD_WF_ELEMENT_DATE_DIGIT, month | day, followed by CD_WF_ELEMENT_WEEKDAY_TEXT.
        elements.add(WatchFaceElement(type = 5, align = 1, resDescIndex = calendarStart,
            resDescCount = 11, xOffset = DATE_X, yOffset = style.dateTop,
            dateDigitData = WatchFaceElement.DateDigitData(flag = 6)).toByteArray().also { it[10] = 1 })
        elements.add(WatchFaceElement(type = 13, align = 1, resDescIndex = calendarStart + 11,
            resDescCount = 7, xOffset = WEEK_X, yOffset = style.dateTop).toByteArray().also { it[10] = 1 })
        val base = 64 + elements.size * 64 + images.size * 32
        val out = java.nio.ByteBuffer.allocate(base + images.sumOf { (it.size + 3) and -4 })
        out.position(64)
        elements.forEach { out.put(it) }
        var offset = base
        images.forEachIndexed { i, image ->
            val w = when (i) { 0 -> THUMB; 1 -> SIZE; in 2..11 -> DIGIT_W
                in 12 until calendarStart -> STEP_W
                else -> labelWidth(i - calendarStart) }
            val h = when { i < 2 -> w; i < 12 -> DIGIT_H; i < calendarStart -> STEP_H; else -> DATE_H }
            require(image.size in 1..0xffffff)
            val desc = WatchFaceResourceDescriptor(dataSize = image.size, dataOffset = offset,
                imageDesc = WatchFaceResourceDescriptor.ImageDesc(colorFormat = 1, paletteFormat = 0,
                    compressMode = 0, width = w, height = h)).toByteArray()
            desc[11] = 1 // LVGL SiFli EZIP flag, as in the built-in .ef files
            out.put(desc)
            offset += (image.size + 3) and -4
        }
        check(out.position() == base)
        images.forEach { out.put(it); out.position((out.position() + 3) and -4) }
        val bytes = out.array()

        val header = WatchFaceHeader(timestamp = id.toLong(), size = bytes.size, crc = 0,
            platform = WatchFaceEnumUtil.McuPlatform.SIFLI.value, elementCount = elements.size,
            resDescCount = images.size, version = 0, type = 0, feature = 0)
        header.toByteArray().copyInto(bytes)
        // CRC includes the platform, counts and all remaining header fields.
        header.crc = java.lang.Short.reverseBytes(streamCrc(bytes.copyOfRange(14, bytes.size)).toShort()).toInt() and 65535
        header.toByteArray().copyInto(bytes)
        return bytes
    }

    fun decorate(bg: Bitmap, style: FaceStyle, photo: Boolean) {
        require(bg.width == SIZE && bg.height == SIZE)
        val canvas = Canvas(bg)
        canvas.clipPath(Path().apply { addCircle(233f, 233f, 232f, Path.Direction.CW) })
        details(canvas, style, photo)
    }

    fun build(id: Int, photo: Bitmap?, style: FaceStyle, preview: (Bitmap) -> Unit = {}): ByteArray {
        val bg = photo?.copy(Bitmap.Config.RGB_565, true) ?: background()
        decorate(bg, style, photo != null)
        val thumb = Bitmap.createScaledBitmap(render(bg, style), THUMB, THUMB, true)
        preview(thumb)
        val steps = if (style.steps) Array(10) { encode(digit(it, style, true), true) } else emptyArray()
        return pack(id, encode(thumb, false), encode(bg, false),
            Array(10) { encode(digit(it, style), true) },
            Array(labels.size) { encode(label(it, style), true) }, style, steps)
    }
}

internal object FaceTransfer {
    @Volatile var state: FirmwareOta.State? = null
        private set

    @Synchronized fun consume(result: FirmwareOta.State) {
        if (state === result && !result.running) state = null
    }

    private fun Bitmap.png() = ByteArrayOutputStream().use {
        check(compress(Bitmap.CompressFormat.PNG, 100, it))
        it.toByteArray()
    }

    @Synchronized fun start(address: String, photo: Bitmap?, style: FaceStyle,
                            history: FaceHistory, saved: SavedFace?) {
        if (state != null || MusicTransfer.state != null || FirmwareOta.state != null) return
        state = FirmwareOta.State("워치 페이스 생성 중…", true)
        kotlin.concurrent.thread(name = "g17k-face") {
            val message = try {
                val id = history.nextId(System.currentTimeMillis())
                lateinit var thumb: Bitmap
                val bytes = GolfFace.build(id, photo, style) { thumb = it }
                val result = UpdaterBleService.withWatch { device, io ->
                    check(device == address) { "워치가 변경됐습니다. 다시 선택해 주세요." }
                    state = FirmwareOta.State("워치 페이스 등록 개수 확인 중…", true)
                    io.sendFace(bytes) { state = FirmwareOta.State("워치 페이스 전송 $it%", true) }
                    state = FirmwareOta.State("워치 페이스 등록 확인 중…", true)
                    try {
                        Thread.sleep(900)
                        if (io.hasFace(id)) null
                        else "전송은 끝났지만 워치 목록에 새 페이스가 없습니다.\nID $id"
                    } catch (e: Exception) {
                        "전송 후 워치 등록을 확인하지 못했습니다.\nID $id\n" + e.message.orEmpty()
                    }
                }
                result ?: try {
                    val preview = Bitmap.createScaledBitmap(thumb, 160, 160, true).png()
                    history.save(id, style, saved?.photo ?: photo?.png(), preview, System.currentTimeMillis())
                    "워치 페이스 등록 확인\n워치에서 배경과 시간 표시를 확인하세요."
                } catch (e: Exception) {
                    "워치 페이스 등록 확인\n스마트폰 히스토리를 저장하지 못했습니다."
                }
            } catch (e: LinkageError) {
                "워치 페이스 변환 라이브러리를 불러올 수 없습니다."
            } catch (e: Exception) {
                "워치 페이스 전송 실패\n" + (e.message ?: "워치 연결을 확인하세요.")
            }
            state = FirmwareOta.State(message, false)
        }
    }
}
