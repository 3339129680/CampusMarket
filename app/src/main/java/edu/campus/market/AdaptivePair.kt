package edu.campus.market

import android.content.Context
import android.util.AttributeSet
import android.widget.LinearLayout

/** 价格、成色和交易操作均按实际字宽排布。空间不足时，第二项另起一行。 */
class AdaptivePair @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    LinearLayout(context, attrs) {
    // 订单标题可折行，保留一定阅读宽度后把剩余空间都分给它。
    var flexibleFirstMin = 0

    init { isBaselineAligned = false }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (childCount != 2) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val first = getChildAt(0)
        val last = getChildAt(1)
        val gap = (6 * resources.displayMetrics.density).toInt()
        val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val stack = if (last.visibility == GONE || MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            false
        } else {
            last.measure(free, free)
            if (flexibleFirstMin == 0) first.measure(free, free)
            val needed = if (flexibleFirstMin > 0) flexibleFirstMin else first.measuredWidth
            needed + gap + last.measuredWidth > available
        }
        orientation = if (stack) VERTICAL else HORIZONTAL
        if (flexibleFirstMin > 0) {
            (first.layoutParams as LayoutParams).apply {
                width = if (stack) LayoutParams.MATCH_PARENT else 0
                weight = if (stack) 0f else 1f
            }
        }
        (last.layoutParams as LayoutParams).apply {
            leftMargin = if (!stack && layoutDirection == LAYOUT_DIRECTION_LTR) gap else 0
            rightMargin = if (!stack && layoutDirection == LAYOUT_DIRECTION_RTL) gap else 0
            topMargin = if (stack) gap else 0
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
