package edu.campus.market

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.widget.ImageView
import android.content.Intent
import android.graphics.Typeface
import android.widget.ImageButton
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** 按瀑布流实际分配的列宽测量封面，避免固定高度在不同屏宽下裁掉主体。 */
class SquareCover(context: Context, attrs: android.util.AttributeSet) : android.widget.ImageView(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val side = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
        super.onMeasure(side, side)
    }
}

/** 四个页面共用导航，发布是独立操作。 */
class BottomBar(private val screen: Screen) : LinearLayout(screen) {
    companion object {
        const val FROM_TAB = "market.fromTab"
    }

    private val labels = listOf("首页", "同城", "消息", "我的")
    private val icons = listOf(R.drawable.ic_store, R.drawable.ic_location, R.drawable.ic_chats, R.drawable.ic_account)
    private var active = -1
    private var movement: ValueAnimator? = null
    private var position = 0f

    // 用相对位置绘制胶囊，切换 Activity 时从上一个标签接续，不移动页面。
    private val tabs = object : LinearLayout(screen) {
        private val selection = context.getDrawable(R.drawable.nav_active)!!.mutate()

        override fun dispatchDraw(canvas: Canvas) {
            if (active >= 0) {
                val first = getChildAt(0)
                val last = getChildAt(childCount - 1)
                val left = first.left + ((last.left - first.left) * position / (childCount - 1)).toInt()
                selection.setBounds(left, paddingTop, left + first.width, height - paddingBottom)
                selection.draw(canvas)
            }
            super.dispatchDraw(canvas)
        }
    }

    private inner class Tab(index: Int) : LinearLayout(screen) {
        val icon = ImageView(context).apply { setImageResource(icons[index]) }
        private val badge = if (index == 2) TextView(context).apply {
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            setBackgroundResource(R.drawable.badge)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = GONE
        } else null
        val caption = TextView(context).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            maxLines = 1
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            clipChildren = false
            clipToPadding = false
            isFocusable = true
            setPadding(0, dp(3), 0, dp(3))
            addView(FrameLayout(context).apply {
                clipChildren = false
                addView(icon, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
                badge?.let { addView(it, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL)) }
            }, LayoutParams(-1, dp(24)))
            addView(caption, LayoutParams(-1, -2).apply { topMargin = dp(1) })
            setOnClickListener { navigate(index) }
            MarketMotion.press(this, .9f)
        }

        fun update(title: String, selected: Boolean, unread: Int) {
            val description = if (unread > 0) "消息，${unread} 条未读" else title
            if (isSelected == selected && contentDescription == description) return
            badge?.apply {
                visibility = if (unread > 0) VISIBLE else GONE
                // 大字号时用圆点给图标留出空间，读屏始终播报准确数量。
                val dot = resources.configuration.fontScale > 1.3f
                text = if (dot || unread <= 0) "" else if (unread > 99) "99+" else unread.toString()
                minWidth = dp(if (dot) 9 else 16)
                minHeight = minWidth
                val inset = dp(if (dot) 0 else 3)
                setPadding(inset, 0, inset, 0)
                layoutParams = layoutParams.apply { height = if (dot) dp(9) else LayoutParams.WRAP_CONTENT }
                translationX = dp(12).toFloat()
                translationY = -dp(4).toFloat()
            }
            val tint = context.getColor(if (selected) R.color.accent else R.color.sub)
            isSelected = selected
            contentDescription = description
            caption.text = title
            caption.setTextColor(tint)
            caption.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            icon.setColorFilter(tint)
        }
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(6), dp(12), dp(8))
        tabs.setBackgroundResource(R.drawable.nav)
        tabs.setPadding(dp(4), dp(4), dp(4), dp(4))
        tabs.gravity = Gravity.CENTER_VERTICAL
        tabs.clipChildren = false
        addView(tabs, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        for (i in labels.indices) tabs.addView(Tab(i), LayoutParams(0, -2, 1f))
        val publish = ImageButton(context).apply {
            contentDescription = "发布闲置"
            setImageResource(R.drawable.ic_compose)
            setColorFilter(android.graphics.Color.WHITE)
            setBackgroundResource(R.drawable.button_dark)
            stateListAnimator = null
            MarketMotion.press(this, .86f, 32f)
            setOnClickListener {
                screen.startActivity(Intent(screen, Publish::class.java).putExtra(FROM_TAB, active))
            }
        }
        addView(publish, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(10) })
    }

    fun bind() {
        val next = when (screen) {
            is Home -> if (screen.isCityMode()) 1 else 0
            is Inbox -> 2
            is Profile -> 3
            else -> return
        }
        if (active != next) {
            movement?.cancel()
            active = next
            position = next.toFloat()
            tabs.invalidate()
        }
        val unread = screen.session.prefs.getInt("unread:" + screen.session.user, 0)
        for (i in labels.indices) {
            (tabs.getChildAt(i) as Tab).update(labels[i], i == active, if (i == 2) unread else 0)
        }
    }

    fun isCurrent(index: Int) = index == active

    fun animateSelection(from: Int) {
        if (!MarketMotion.enabled || active !in labels.indices || from !in labels.indices) return
        val icon = (tabs.getChildAt(active) as Tab).icon
        when (active) {
            0 -> MarketMotion.pop(icon, peak = 1.17f, lift = 1f)
            1 -> MarketMotion.pop(icon, peak = 1.08f, lift = 4f)
            2 -> MarketMotion.pop(icon, peak = 1.1f, tilt = 12f)
            3 -> MarketMotion.pop(icon, peak = 1.2f)
        }
        if (from == active) return
        movement?.cancel()
        position = from.toFloat()
        movement = ValueAnimator.ofFloat(position, active.toFloat()).apply {
            duration = 245
            interpolator = MarketMotion.ease
            addUpdateListener {
                position = it.animatedValue as Float
                tabs.invalidate()
            }
            start()
        }
    }

    private fun navigate(index: Int) {
        val target = when (index) {
            0, 1 -> Intent(screen, Home::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("city", index == 1)
            2 -> Intent(screen, Inbox::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            else -> Intent(screen, Profile::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        screen.startActivity(target.putExtra(FROM_TAB, active))
    }

    override fun onDetachedFromWindow() {
        movement?.cancel()
        position = active.toFloat()
        super.onDetachedFromWindow()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
