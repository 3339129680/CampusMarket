package edu.campus.market

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View

/** 邮戳以封面短边的千分之一为单位，圆心对齐图片中心。 */
class SoldStamp(context: Context, attrs: AttributeSet) : View(context, attrs) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val waves = Path().apply {
        for (i in 0..3) {
            val y = i * 26f - 39f
            moveTo(159f, y)
            cubicTo(195f, y - 8f, 207f, y - 5f, 228f, y + 3f)
            cubicTo(253f, y + 12f, 271f, y - 2f, 305f, y - 5f)
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0x49212124)
        val unit = minOf(width, height) / 1000f
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(unit, unit)
        canvas.rotate(-19f)

        ink.style = Paint.Style.STROKE
        ink.color = 0xBC29292C.toInt()
        ink.strokeWidth = 12f
        canvas.drawCircle(0f, 0f, 151f, ink)
        ink.strokeWidth = 4f
        canvas.drawCircle(0f, 0f, 131f, ink)
        ink.strokeWidth = 10f
        canvas.drawPath(waves, ink)

        ink.style = Paint.Style.FILL
        ink.textSize = 27f
        ink.color = 0xB229292C.toInt()
        canvas.drawText("CAMPUS", 0f, -82f, ink)
        canvas.drawText("SOLD OUT", 0f, 104f, ink)

        ink.color = 0xCC2C2B2E.toInt()
        canvas.drawRoundRect(-165f, -65f, 165f, 65f, 18f, 18f, ink)
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = 6f
        ink.color = 0x98202023.toInt()
        canvas.drawRoundRect(-152f, -52f, 152f, 52f, 10f, 10f, ink)

        ink.style = Paint.Style.FILL_AND_STROKE
        ink.strokeWidth = 3f
        ink.textSize = 77f
        ink.color = 0xD9E0DEDB.toInt()
        canvas.drawText("卖掉了", 0f, -(ink.ascent() + ink.descent()) / 2f, ink)
        canvas.restore()
    }
}
