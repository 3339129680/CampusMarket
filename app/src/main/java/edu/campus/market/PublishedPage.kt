package edu.campus.market

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class PublishedPage : TradePage() {
    private var selected = 0
    private var keyword = ""
    private var goods: List<Good>? = null
    private var mutating = false
    private var loading = false
    private var changes = 0
    private lateinit var records: LinearLayout
    private lateinit var hint: TextView
    private lateinit var filters: HorizontalScrollView
    private val names = listOf("在售", "草稿", "已下架")

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        startPage("我发布的")
        search("搜索我的闲置") { keyword = it; render() }
        filters = tabs(names, selected, ::choose)
        body.addView(filters)
        hint = status()
        records = column()
        body.addView(ScrollView(this).apply { addView(records) }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    override fun onResume() {
        super.onResume()
        if (session.token.isEmpty()) return
        render()
        load()
    }

    private fun choose(index: Int) {
        if (selected == index) return
        selected = index
        body.removeViewAt(2)
        filters = tabs(names, index, ::choose)
        body.addView(filters, 2)
        render()
        reveal(records)
    }

    override fun onSignal() {
        if (selected != 1 && !mutating && session.token.isNotEmpty()) load()
    }

    private fun load() {
        if (loading) return
        loading = true
        val version = changes
        submit(object : Job<List<Good>>() {
            override fun run() = Api.goods(Api.call("/mine", session.token, null))
            override fun done(value: List<Good>) {
                loading = false
                if (version != changes || goods == value) return
                val first = goods == null
                goods = value
                render()
                if (first && selected != 1 && records.childCount > 0) reveal(records)
            }
            override fun failed(message: String) {
                loading = false
                if (selected == 1) return
                if (goods == null) notice(hint, "商品加载失败，点击重试", ::load)
                else toast("商品刷新失败，继续显示已加载记录")
            }
        })
    }

    private fun render() {
        records.removeAllViews()
        if (selected == 1) {
            val ownGoods = goods.orEmpty().filterNot(Good::archived)
            for (g in listOf<Good?>(null) + ownGoods) {
                val prefs = getSharedPreferences("draft-" + session.user + (g?.let { "-edit-${it.id}" } ?: ""), MODE_PRIVATE)
                if (!prefs.contains("title")) continue
                if (g != null && prefs.getInt("revision", -1) != g.revision) continue
                val title = prefs.getString("title", "").orEmpty().ifBlank { "未命名草稿" }
                val draftPrice = prefs.getString("price", "").orEmpty()
                if (title == "未命名草稿" && draftPrice.isBlank() && prefs.getString("content", prefs.getString("description", "")).isNullOrBlank() &&
                    prefs.getString("pictures", "[]") == "[]") continue
                if (!title.contains(keyword, true)) continue
                records.addView(panel().apply {
                    addView(label(title, 15f, true))
                    addView(action("继续编辑", true) {
                        startActivity(Intent(this@PublishedPage, Publish::class.java)
                            .putExtra("resumeDraft", true).apply { if (g != null) putExtra("good", g) })
                    })
                })
            }
            notice(hint, if (records.childCount == 0) "暂无草稿" else null)
            return
        }
        val source = goods
        if (source == null) {
            notice(hint, "正在加载商品…")
            return
        }
        for (g in source.filter { it.archived() == (selected == 2) && it.title.contains(keyword, true) }) {
            records.addView(panel().apply {
                addView(line().apply {
                    addView(coverFor(g.id, g.revision, 72))
                    addView(column().apply {
                        addView(label(g.title, 15f, true))
                        addView(label("¥" + money(g.price), 16f, true).apply { setTextColor(getColor(R.color.price)) })
                        addView(label(g.displayState() + " · 浏览 ${g.views} · 想要 ${g.wants}", 12f).apply { setTextColor(ash) })
                    }, weight())
                    setOnClickListener { open(Detail::class.java, g) }
                })
                if (g.blocked == 0 && g.ownerDisabled == 0 && !g.soldOut() && g.offMarket == 0) addView(line().apply {
                    gravity = android.view.Gravity.END
                    if (g.status == "在售" && g.hidden != 0) {
                        addView(action("重新上架", true) { change(g, "show") })
                    } else if (g.status == "在售") {
                        addView(action("改价") { price(g) })
                        addView(action("编辑") { open(Publish::class.java, g) }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
                        addView(action("下架") {
                            AlertDialog.Builder(this@PublishedPage).setMessage("下架后，商品将从集市隐藏。")
                                .setNegativeButton("取消", null).setPositiveButton("下架") { _, _ -> change(g, "hide") }.show()
                        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
                    }
                    addView(action("标记已售") {
                        AlertDialog.Builder(this@PublishedPage).setTitle("确认将商品标为已售？")
                            .setMessage("标记后其他同学将无法继续下单。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("确认成交") { _, _ -> change(g, "sell") }.show()
                    }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
                })
            })
        }
        notice(hint, if (records.childCount == 0) "暂无符合条件的商品" else null)
    }

    private fun price(good: Good) {
        val amount = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(money(good.price))
        }
        val dialog = AlertDialog.Builder(this).setTitle("修改售价（元）").setView(amount)
            .setNegativeButton("取消", null).setPositiveButton("保存", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = parsePrice(amount.text.toString().trim())
                if (value == null || value <= 0) {
                    amount.error = "请输入有效的正数价格"
                } else {
                    dialog.dismiss()
                    change(good, "price", mapOf("price" to value))
                }
            }
        }
        dialog.show()
    }

    private fun change(good: Good, action: String, data: Map<String, Any> = emptyMap()) {
        if (mutating) return
        mutating = true
        submit(object : Job<Good>() {
            override fun run() = gson.fromJson(Api.call("/goods/${good.id}/$action", session.token, data), Good::class.java)
            override fun done(value: Good) {
                mutating = false
                changes++
                goods = goods?.map { if (it.id == value.id) value else it }
                render()
            }
            override fun failed(message: String) {
                mutating = false
                toast(message)
                load()
            }
        })
    }
}
