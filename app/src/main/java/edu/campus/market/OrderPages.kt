package edu.campus.market

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

abstract class TradePage : Screen() {
    protected lateinit var body: LinearLayout
    protected val ash get() = getColor(R.color.sub)

    protected fun startPage(title: String) {
        body = column().apply { setBackgroundColor(getColor(R.color.bg)) }
        val bar = line().apply {
            setBackgroundColor(getColor(R.color.surface))
            setPadding(dp(4), 0, dp(4), 0)
            minimumHeight = dp(56)
        }
        bar.addView(layoutInflater.inflate(R.layout.back_button, bar, false).apply {
            setOnClickListener { finish() }
        })
        bar.addView(label(title, 18f, true).apply { gravity = Gravity.CENTER }, weight())
        bar.addView(View(this), LinearLayout.LayoutParams(dp(48), 1))
        body.addView(bar, LinearLayout.LayoutParams(-1, -2))
        setContentView(body)
    }

    protected fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    protected fun line() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    protected fun weight() = LinearLayout.LayoutParams(0, -2, 1f)
    protected fun label(value: String, size: Float = 14f, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(getColor(R.color.ink))
        if (bold) setTypeface(null, Typeface.BOLD)
    }
    protected fun action(title: String, primary: Boolean = false, click: () -> Unit) = label(title, 13f, true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(44)
        setPadding(dp(12), 0, dp(12), 0)
        setBackgroundResource(if (primary) R.drawable.button_yellow else R.drawable.pill)
        setOnClickListener { click() }
        MarketMotion.press(this)
    }
    protected fun panel() = column().apply {
        setPadding(dp(13), dp(12), dp(13), dp(12))
        setBackgroundResource(R.drawable.card_bg)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(12), dp(6), dp(12), dp(6))
        }
    }
    protected fun status() = label("", 13f).apply {
        gravity = Gravity.CENTER
        setTextColor(ash)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        body.addView(this, LinearLayout.LayoutParams(-1, -2))
    }
    protected fun search(hintText: String, change: (String) -> Unit) {
        val searchBar = column().apply { setBackgroundColor(getColor(R.color.surface)) }
        searchBar.addView(EditText(this).apply {
            hint = hintText
            textSize = 14f
            minHeight = dp(44)
            setTextColor(getColor(R.color.ink))
            setHintTextColor(ash)
            setSingleLine()
            setBackgroundResource(R.drawable.pill)
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
            compoundDrawablePadding = dp(8)
            setPadding(dp(12), 0, dp(12), 0)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) = change(s?.toString().orEmpty().trim())
            })
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(8), dp(12), dp(4)) })
        body.addView(searchBar, LinearLayout.LayoutParams(-1, -2))
    }
    protected fun tabs(names: List<String>, current: Int, choose: (Int) -> Unit): HorizontalScrollView =
        HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            setBackgroundColor(getColor(R.color.surface))
            addView(line().apply {
                setPadding(dp(8), 0, dp(8), 0)
                names.forEachIndexed { index, name ->
                    val active = index == current
                    val item = column().apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        minimumWidth = dp(58)
                        isSelected = active
                        setOnClickListener { choose(index) }
                        MarketMotion.press(this)
                        addView(label(name, 14f, active).apply {
                            gravity = Gravity.CENTER
                            minHeight = dp(44)
                            maxLines = 1
                            if (!active) setTextColor(ash)
                        }, LinearLayout.LayoutParams(-1, -2))
                        addView(View(this@TradePage).apply {
                            setBackgroundColor(if (active) getColor(R.color.accent) else android.graphics.Color.TRANSPARENT)
                        }, LinearLayout.LayoutParams(dp(18), dp(3)))
                    }
                    addView(item, LinearLayout.LayoutParams(-2, -2, 1f))
                }
            })
        }
    protected fun coverFor(id: Int, revision: Int, size: Int) = ImageView(this).apply {
        background = getDrawable(R.drawable.loading_block)
        clipToOutline = true
        scaleType = ImageView.ScaleType.CENTER_CROP
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply { marginEnd = dp(10) }
        picture(this, id, 0, false, revision)
    }
}

private fun Order.displayState() = when (state) {
    "已付款" -> "待发货"
    "已发货" -> "待收货"
    "已完成" -> "交易成功"
    else -> state
}
private fun Order.needsReview() = state == "已完成" && reviewedByMe == 0

abstract class OrderPage : TradePage() {
    protected fun peer(order: Order) = if (order.buyer == session.user) order.seller else order.buyer
    protected fun peerName(order: Order) = order.peerNickname?.takeIf { it.isNotBlank() } ?: peer(order)

    protected fun orderCard(order: Order, onOpen: (() -> Unit)? = null): LinearLayout = panel().apply {
        addView(line().apply {
            addView(ImageView(this@OrderPage).apply { avatar(this, peer(order)) },
                LinearLayout.LayoutParams(dp(29), dp(29)).apply { marginEnd = dp(8) })
            addView(label(peerName(order), 15f, true).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, weight())
            addView(label(order.displayState(), 13f, true).apply { setTextColor(getColor(R.color.accent)) })
        }, LinearLayout.LayoutParams(-1, -2))
        addView(line().apply {
            setPadding(0, dp(12), 0, dp(8))
            addView(coverFor(order.goods, order.revision, 72))
            addView(AdaptivePair(this@OrderPage).apply {
                gravity = Gravity.CENTER_VERTICAL
                val title = label(order.title ?: "商品 #${order.goods}", 15f, true)
                flexibleFirstMin = (6 * title.textSize).toInt()
                addView(column().apply {
                    addView(title.apply {
                        maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    if (!order.area.isNullOrBlank()) addView(label(order.area.orEmpty(), 12f).apply {
                        setTextColor(ash)
                        breakStrategy = android.text.Layout.BREAK_STRATEGY_BALANCED
                    })
                })
                addView(label("¥" + BigDecimal.valueOf(order.price.toLong(), 2).toPlainString(), 16f, true))
            }, weight())
        }, LinearLayout.LayoutParams(-1, -2))
        if (onOpen != null) setOnClickListener { onOpen() }
    }

    protected fun contact(order: Order) {
        submit(object : Job<Good>() {
            override fun run(): Good = gson.fromJson(Api.call("/goods/${order.goods}", session.token, null), Good::class.java)
            override fun done(value: Good) {
                startActivity(Intent(this@OrderPage, Chat::class.java).putExtra("good", value)
                    .putExtra("buyer", order.buyer).putExtra("peerName", peerName(order)))
            }
            override fun failed(message: String) = toast(message)
        })
    }

    protected fun contactLabel(order: Order) = if (order.buyer == session.user) "联系卖家" else "联系买家"

    protected fun primaryLabel(order: Order): String = when {
        order.state == "待付款" && order.buyer == session.user -> "去付款"
        order.state == "已付款" && order.seller == session.user -> "去发货"
        order.state == "已发货" && order.buyer == session.user -> "确认收货"
        order.needsReview() -> "去评价"
        order.state == "已完成" && order.reviewCount >= 2 -> "查看评价"
        else -> "订单详情"
    }
}

class OrdersPage : OrderPage() {
    private var selected = 0
    private var keyword = ""
    private var loaded = false
    private val selling by lazy { intent.getBooleanExtra("selling", false) }
    private val names = listOf("全部", "待付款", "待发货", "待收货", "待评价")
    private var all = emptyList<Order>()
    private var visible = emptyList<Order>()
    private lateinit var list: RecyclerView
    private lateinit var hint: TextView
    private lateinit var filters: HorizontalScrollView
    private val adapter = object : RecyclerView.Adapter<CardHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = CardHolder(column().apply {
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        override fun getItemCount() = visible.size
        override fun onBindViewHolder(holder: CardHolder, position: Int) {
            val order = visible[position]
            val card = orderCard(order) { detail(order) }
            card.addView(AdaptivePair(this@OrdersPage).apply {
                gravity = Gravity.END
                addView(action(contactLabel(order)) { contact(order) }.apply { minimumWidth = dp(78) })
                addView(action(primaryLabel(order), true) { detail(order) }.apply { minimumWidth = dp(88) })
            }, LinearLayout.LayoutParams(-1, -2))
            holder.box.removeAllViews()
            holder.box.addView(card)
        }
    }
    private class CardHolder(val box: LinearLayout) : RecyclerView.ViewHolder(box)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        startPage(if (selling) "我卖出的" else "我买到的")
        search("搜索订单商品") { keyword = it; render() }
        filters = tabs(names, selected, ::choose)
        body.addView(filters)
        hint = status()
        list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@OrdersPage)
            adapter = this@OrdersPage.adapter
            itemAnimator = null
        }
        body.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun choose(index: Int) {
        if (selected == index) return
        selected = index
        val x = filters.scrollX
        body.removeViewAt(2)
        filters = tabs(names, selected, ::choose)
        body.addView(filters, 2)
        filters.post { filters.scrollTo(x, 0) }
        list.scrollToPosition(0)
        render()
        reveal(list)
    }

    override fun onResume() {
        super.onResume()
        if (session.token.isNotEmpty()) load()
    }

    private fun load() {
        if (!loaded) notice(hint, "正在加载订单…")
        submit(object : Job<List<Order>>() {
            override fun run() = Api.orders(session.token, if (selling) "seller" else "buyer")
            override fun done(value: List<Order>) {
                val first = !loaded
                all = value
                loaded = true
                render()
                if (first && visible.isNotEmpty()) reveal(list)
            }
            override fun failed(message: String) {
                if (loaded) toast("订单刷新失败，继续显示已加载订单")
                else notice(hint, "订单加载失败，点击重试", ::load)
            }
        })
    }

    private fun render() {
        if (!loaded) return
        visible = all.filter {
            it.title.orEmpty().contains(keyword, true) && when (selected) {
                1 -> it.state == "待付款"
                2 -> it.state == "已付款"
                3 -> it.state == "已发货"
                4 -> it.needsReview()
                else -> true
            }
        }
        adapter.notifyDataSetChanged()
        notice(hint, if (visible.isEmpty()) "暂无符合条件的订单" else null)
    }

    private fun detail(order: Order) {
        startActivity(Intent(this, OrderDetailPage::class.java).putExtra("order", order))
    }
}

class OrderDetailPage : OrderPage() {
    private lateinit var order: Order
    private lateinit var content: LinearLayout
    private lateinit var hint: TextView
    private var busy = false
    private var refreshVersion = 0

    @Suppress("DEPRECATION")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        order = intent.getSerializableExtra("order") as? Order ?: run { finish(); return }
        startPage("订单详情")
        hint = status()
        content = column()
        body.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        render()
    }

    override fun onResume() {
        super.onResume()
        if (!isFinishing && session.token.isNotEmpty()) load()
    }

    private fun load() {
        if (busy) return
        val version = ++refreshVersion
        submit(object : Job<Order>() {
            override fun run() = Api.orderDetail(session.token, order.id)
            override fun done(value: Order) {
                if (version != refreshVersion) return
                order = value
                notice(hint, null)
                render()
            }
            override fun failed(message: String) {
                if (version == refreshVersion) notice(hint, "订单刷新失败，点击重试", ::load)
            }
        })
    }

    private fun render() {
        val timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
            .withZone(ZoneId.systemDefault())
        content.removeAllViews()
        content.addView(orderCard(order))
        content.addView(panel().apply {
            addView(label("交易进度", 17f, true))
            addView(label("订单号 #${order.id}", 13f))
            listOf("下单" to order.at, "付款" to order.paid, "发货" to order.shipped, "确认收货" to order.done)
                .filter { it.second > 0 }.forEach { (stage, at) ->
                    val timestamp = timeFormat.format(Instant.ofEpochMilli(at))
                    addView(label(stage + "　" + timestamp, 13f).apply { setPadding(0, dp(8), 0, 0) })
                }
            addView(AdaptivePair(this@OrderDetailPage).apply {
                gravity = Gravity.END
                addView(action(contactLabel(order)) { contact(order) })
                val text = primaryLabel(order)
                if (text != "订单详情") {
                    addView(action(text, true) { primary() }.apply { isEnabled = !busy })
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        })
    }

    private fun primary() {
        if (busy) return
        when (primaryLabel(order)) {
            "去付款" -> PaySheet(this, order, Runnable { load() }).show()
            "去发货" -> confirm("确认已交付商品并标记为已发货？", "ship")
            "确认收货" -> confirm("确认已收到商品？确认后将完成交易。", "confirm")
            "去评价" -> review()
            "查看评价" -> showReviews()
        }
    }

    private fun confirm(message: String, action: String) {
        AlertDialog.Builder(this).setMessage(message).setNegativeButton("取消", null)
            .setPositiveButton("确认") { _, _ -> mutate { Api.orderAction(session.token, order.id, action) } }.show()
    }

    private fun review() {
        val ratings = arrayOf("好评", "中评", "差评")
        AlertDialog.Builder(this).setTitle("选择评价").setItems(ratings) { _, index ->
            val field = EditText(this).apply {
                hint = "评价内容（选填）"
                filters = arrayOf(android.text.InputFilter.LengthFilter(200))
            }
            AlertDialog.Builder(this).setTitle(ratings[index]).setView(field).setNegativeButton("取消", null)
                .setPositiveButton("提交") { _, _ ->
                    val comment = field.text.toString().trim()
                    mutate { Api.review(session.token, order.id, ratings[index], comment) }
                }.show()
        }.setNegativeButton("取消", null).show()
    }

    private fun showReviews() {
        val reviews = order.orderReviews.orEmpty()
        val message = reviews.joinToString("\n\n") {
            (if (it.author == session.user) "我的评价" else "对方评价") + " · " + it.rating + "\n" + it.body.ifBlank { "未填写评语" }
        }
        AlertDialog.Builder(this).setTitle("订单评价").setMessage(message.ifEmpty { "正在获取评价，请刷新订单" })
            .setPositiveButton("关闭", null).show()
    }

    private fun mutate(work: () -> Order) {
        if (busy) return
        refreshVersion++
        busy = true
        render()
        submit(object : Job<Order>() {
            override fun run() = work()
            override fun done(value: Order) {
                busy = false
                order = value
                render()
                load()
            }
            override fun failed(message: String) {
                busy = false
                toast(message)
                render()
                load()
            }
        })
    }
}
