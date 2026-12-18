package edu.campus.market

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import kotlin.math.hypot
import kotlin.math.roundToInt

/** 主页、资料卡和裁剪预览采用相同的宽高比。 */
class CoverImage(context: Context, attrs: AttributeSet) : ImageView(context, attrs) {
    private var selection: CoverSelection? = null
    private var onAdjusted: (() -> Unit)? = null
    private var lastX = 0f
    private var lastY = 0f
    private var span = 0f
    private val grid = Paint().apply {
        color = 0x99ffffff.toInt()
        strokeWidth = resources.displayMetrics.density
        setShadowLayer(2f, 0f, 0f, 0x66000000)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (w / CoverCrop.ASPECT).roundToInt())
    }

    internal fun edit(value: CoverSelection, changed: () -> Unit) {
        selection = value
        onAdjusted = changed
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val value = selection ?: return super.onDraw(canvas)
        value.draw(canvas, width, height)
        if (isPressed) for (i in 1..2) {
            val x = width * i / 3f
            val y = height * i / 3f
            canvas.drawLine(x, 0f, x, height.toFloat(), grid)
            canvas.drawLine(0f, y, width.toFloat(), y, grid)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val crop = selection?.crop ?: return super.onTouchEvent(event)
        if (width == 0 || height == 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent.requestDisallowInterceptTouchEvent(false)
                isPressed = false
                invalidate()
                return true
            }
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                isPressed = true
                invalidate()
            }
        }

        // 抬起的指针仍在本次事件内。用剩余指针重建基准，避免切回单指时跳动。
        val skip = if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) event.actionIndex else -1
        val a = if (skip == 0) 1 else 0
        val b = if (skip == a + 1) a + 2 else a + 1
        var x = event.getX(a)
        var y = event.getY(a)
        var distance = 0f
        if (b < event.pointerCount) {
            distance = hypot(event.getX(b) - x, event.getY(b) - y)
            x = (x + event.getX(b)) / 2f
            y = (y + event.getY(b)) / 2f
        }
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            val factor = if (span > 1f && distance > 1f) distance / span else 1f
            crop.adjust(crop.zoom * factor, x / width, y / height, (x - lastX) / width, (y - lastY) / height)
            onAdjusted?.invoke()
            invalidate()
        }
        lastX = x
        lastY = y
        span = distance
        return true
    }

    private val directions = mapOf(
        R.id.panUp to Triple("图片上移", 0f, -.1f),
        R.id.panDown to Triple("图片下移", 0f, .1f),
        R.id.panLeft to Triple("图片左移", -.1f, 0f),
        R.id.panRight to Triple("图片右移", .1f, 0f)
    )

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (selection != null) directions.forEach { (id, move) ->
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(id, move.first))
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val move = directions[action]
        val crop = selection?.crop
        if (move == null || crop == null) return super.performAccessibilityAction(action, arguments)
        crop.adjust(dx = move.second, dy = move.third)
        invalidate()
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (selection != null) {
            val action = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> R.id.panUp
                KeyEvent.KEYCODE_DPAD_DOWN -> R.id.panDown
                KeyEvent.KEYCODE_DPAD_LEFT -> R.id.panLeft
                KeyEvent.KEYCODE_DPAD_RIGHT -> R.id.panRight
                else -> return super.onKeyDown(keyCode, event)
            }
            return performAccessibilityAction(action, null)
        }
        return super.onKeyDown(keyCode, event)
    }
}

/** 预览和导出走同一套变换。辅助线仅在控件上绘制，绝不进入上传文件。 */
internal class CoverSelection(val source: Bitmap, val crop: CoverCrop = CoverCrop(source.width, source.height)) {
    private val target = RectF()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun draw(canvas: Canvas, width: Int, height: Int) {
        val sx = width / crop.width
        val sy = height / crop.height
        target.set(-crop.left * sx, -crop.top * sy, (source.width - crop.left) * sx, (source.height - crop.top) * sy)
        canvas.drawBitmap(source, null, target, paint)
    }

    fun render(): Bitmap {
        val width = crop.width.roundToInt().coerceIn(1, 1600)
        val height = (width / CoverCrop.ASPECT).roundToInt().coerceAtLeast(1)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            draw(Canvas(it), width, height)
        }
    }
}
