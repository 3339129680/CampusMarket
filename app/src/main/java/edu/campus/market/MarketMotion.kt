package edu.campus.market

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.StateListAnimator
import android.animation.ValueAnimator
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.EditText
import androidx.recyclerview.widget.RecyclerView

/** 仅动画绘制属性，避免触发布局、打断手势或延后业务回调。 */
internal object MarketMotion {
    val ease = PathInterpolator(.2f, .8f, .25f, 1f)
    val enabled get() = ValueAnimator.areAnimatorsEnabled()

    // 根据原生 pressed 状态还原，滑动取消、快速连点和键盘按下也适用。
    fun press(view: View, scale: Float = .95f, twist: Float = 0f) {
        if (!enabled || view.stateListAnimator != null) return
        fun target(size: Float, angle: Float, time: Long): ObjectAnimator {
            val props = mutableListOf(
                PropertyValuesHolder.ofFloat(View.SCALE_X, size),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, size)
            )
            if (twist != 0f) props.add(PropertyValuesHolder.ofFloat(View.ROTATION, angle))
            return ObjectAnimator.ofPropertyValuesHolder(view, *props.toTypedArray()).apply {
                duration = time
                interpolator = ease
            }
        }
        view.stateListAnimator = StateListAnimator().apply {
            addState(intArrayOf(android.R.attr.state_enabled, android.R.attr.state_pressed), target(scale, twist, 85))
            addState(intArrayOf(), target(1f, 0f, 175))
        }
        view.stateListAnimator.jumpToCurrentState()
    }

    // 首次创建页面时只遍历一次。列表仅处理新挂载的行，复用时沿用原有动画。
    fun bindControls(view: View) {
        if (view is EditText || view is BottomBar) return
        if (view is RecyclerView) {
            view.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(child: View) = bindControls(child)
                override fun onChildViewDetachedFromWindow(child: View) {}
            })
            return
        }
        if (view.hasOnClickListeners() && view.id != R.id.back && view.id != R.id.stickyBack &&
            view.contentDescription != "返回") {
            press(view, if (view is ViewGroup) .978f else .95f)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) bindControls(view.getChildAt(i))
        }
    }

    fun enter(view: View, tab: Boolean) {
        if (!enabled) return
        val start = if (tab) .992f else .978f
        ObjectAnimator.ofPropertyValuesHolder(view,
            PropertyValuesHolder.ofFloat(View.ALPHA, if (tab) .58f else .32f, 1f),
            PropertyValuesHolder.ofFloat(View.SCALE_X, start, 1f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, start, 1f)
        ).apply {
            setAutoCancel(true)
            interpolator = ease
            duration = if (tab) 175L else 215L
            start()
        }
    }

    fun pop(icon: View, peak: Float = 1.16f, lift: Float = 0f, tilt: Float = 0f) {
        if (!enabled) return
        val dy = -lift * icon.resources.displayMetrics.density
        ObjectAnimator.ofPropertyValuesHolder(icon,
            PropertyValuesHolder.ofFloat(View.SCALE_X, .85f, peak, .97f, 1f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, .85f, peak, .97f, 1f),
            PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, 0f, dy, 0f, 0f),
            PropertyValuesHolder.ofFloat(View.ROTATION, 0f, -tilt, tilt * .5f, 0f)
        ).apply {
            setAutoCancel(true)
            duration = 320L
            start()
        }
    }
}
