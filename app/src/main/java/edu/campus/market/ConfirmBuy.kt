package edu.campus.market

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** 参考闲鱼的「确认购买」页：商品、交易方式、顺手买、支付方式、底部确认。 */
class ConfirmBuy : Screen() {

    private lateinit var good: Good
    private val marks = arrayOf("●  ", "○  ")
    private var method = 0

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.confirm_buy)
        good = item()
        v<View>(R.id.cbClose).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                finish()
            }
        })
        v<TextView>(R.id.cbTitle).text = good.title
        v<TextView>(R.id.cbPrice).text = "¥" + money(good.price)
        v<TextView>(R.id.cbMethod).text = if (good.shipping == 1) "包邮" else "校内自提 · 当面验货"
        picture(v<ImageView>(R.id.cbPhoto), good.id, 0, false, good.revision)
        val confirm = v<Button>(R.id.cbConfirm)
        confirm.text = "确认购买 ¥" + money(good.price)
        confirm.setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                confirm()
            }
        })
        bindPay()
        loadRecommend()
    }

    private fun bindPay() {
        val first = v<TextView>(R.id.cbPay1)
        val second = v<TextView>(R.id.cbPay2)
        first.text = marks[0] + "微星支付"
        second.text = marks[1] + "支浮宝"
        val names = arrayOf("微星支付", "支浮宝")
        first.setOnClickListener(PayClick(0, first, second, names))
        second.setOnClickListener(PayClick(1, first, second, names))
    }

    private inner class PayClick(
        private val index: Int,
        private val first: TextView,
        private val second: TextView,
        private val names: Array<String>
    ) : View.OnClickListener {
        override fun onClick(view: View?) {
            method = index
            first.text = marks[if (index == 0) 0 else 1] + names[0]
            second.text = marks[if (index == 1) 0 else 1] + names[1]
        }
    }

    private fun loadRecommend() {
        submit(object : Job<List<Good>>() {
            override fun run(): List<Good> {
                val info = Api.user(session.token, good.owner)
                val list = ArrayList<Good>()
                for (item in info.items) {
                    if (item.id == good.id) continue
                    if (item.status != "在售" || item.hidden != 0) continue
                    list.add(item)
                    if (list.size >= 2) break
                }
                return list
            }

            override fun done(value: List<Good>) {
                v<TextView>(R.id.cbRate).text = "卖家好评率 100%，喜欢就抓紧下单吧～"
                val box = v<LinearLayout>(R.id.cbRecommend)
                box.removeAllViews()
                if (value.isEmpty()) {
                    val empty = TextView(this@ConfirmBuy)
                    empty.text = "卖家没有其他在售宝贝"
                    empty.setTextColor(getColor(R.color.sub))
                    empty.textSize = 12f
                    box.addView(empty)
                    return
                }
                for (item in value) box.addView(miniCard(item))
            }

            override fun failed(message: String) {
                v<TextView>(R.id.cbRate).text = "校内面交，确认后即可付款"
            }
        })
    }

    private fun miniCard(item: Good): View {
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setBackgroundResource(R.drawable.card_bg)
        card.setOnClickListener(OpenGood(item))
        val photo = ImageView(this)
        photo.layoutParams = LinearLayout.LayoutParams(dp(96), dp(96))
        photo.scaleType = ImageView.ScaleType.CENTER_CROP
        picture(photo, item.id, 0, false, item.revision)
        card.addView(photo)
        val title = TextView(this)
        title.text = item.title
        title.textSize = 11f
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        title.setTextColor(getColor(R.color.ink))
        title.setPadding(dp(4), dp(4), dp(4), 0)
        card.addView(title)
        val price = TextView(this)
        price.text = "¥" + money(item.price)
        price.textSize = 12f
        price.setTextColor(getColor(R.color.price))
        price.typeface = Typeface.DEFAULT_BOLD
        price.setPadding(dp(4), dp(2), dp(4), dp(4))
        card.addView(price)
        val params = LinearLayout.LayoutParams(dp(96), -2)
        params.setMargins(0, 0, dp(10), 0)
        card.layoutParams = params
        return card
    }

    private inner class OpenGood(private val item: Good) : View.OnClickListener {
        override fun onClick(view: View?) {
            open(Detail::class.java, item)
        }
    }

    private fun confirm() {
        val button = v<Button>(R.id.cbConfirm)
        button.isEnabled = false
        submit(object : Job<Order>() {
            override fun run(): Order {
                val existing = try {
                    Api.order(session.token, good.id, session.user)
                } catch (e: Exception) {
                    null
                }
                if (existing != null && existing.state == "待付款") return existing
                return Api.createOrder(session.token, good.id)
            }

            override fun done(value: Order) {
                button.isEnabled = true
                PaySheet(this@ConfirmBuy, value, object : Runnable {
                    override fun run() {
                        val intent = Intent(this@ConfirmBuy, Chat::class.java)
                        intent.putExtra("good", good)
                        intent.putExtra("buyer", session.user)
                        startActivity(intent)
                        finish()
                    }
                }).show()
            }

            override fun failed(message: String) {
                button.isEnabled = true
                toast(message)
            }
        })
    }
}
