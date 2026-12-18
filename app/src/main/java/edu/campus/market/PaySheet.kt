package edu.campus.market

import android.app.Dialog
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 模拟收银台：两种支付方式 + 六位数字键盘，不接真实渠道。
 * 详情页「确认购买」与聊天页「去支付」共用这一份。
 */
class PaySheet(private val screen: Screen, private val order: Order, private val onPaid: Runnable?) {

    private val code = TextView(screen)
    private val confirm = Button(screen)
    private var digits = ""

    fun show() {
        val dialog = Dialog(screen)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val card = LinearLayout(screen)
        card.orientation = LinearLayout.VERTICAL
        card.setBackgroundResource(R.drawable.card_bg)
        card.setPadding(screen.dp(20), screen.dp(18), screen.dp(20), screen.dp(18))

        val header = LinearLayout(screen)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        val amount = TextView(screen)
        amount.text = "支付 ¥" + money(order.price)
        amount.textSize = 20f
        amount.setTextColor(screen.getColor(R.color.ink))
        amount.typeface = Typeface.DEFAULT_BOLD
        header.addView(amount, LinearLayout.LayoutParams(0, -2, 1f))
        val close = TextView(screen)
        close.text = "✕"
        close.textSize = 17f
        close.setTextColor(screen.getColor(R.color.sub))
        close.setPadding(screen.dp(14), screen.dp(4), screen.dp(2), screen.dp(4))
        close.setOnClickListener(object : View.OnClickListener {
            override fun onClick(v: View?) {
                dialog.dismiss()
            }
        })
        header.addView(close)
        card.addView(header)

        val hint = TextView(screen)
        hint.text = "模拟支付，不会扣真钱"
        hint.textSize = 12f
        hint.setTextColor(screen.getColor(R.color.sub))
        card.addView(hint)

        val methods = arrayOf("微星支付", "支浮宝")
        val marks = arrayOf("●  ", "○  ")
        val rows = ArrayList<TextView>()
        for (i in 0 until methods.size) {
            val row = TextView(screen)
            row.text = (if (i == 0) marks[0] else marks[1]) + methods[i]
            row.textSize = 15f
            row.setTextColor(screen.getColor(R.color.ink))
            row.setPadding(screen.dp(6), screen.dp(9), screen.dp(6), screen.dp(9))
            row.setOnClickListener(MethodClick(i, rows, methods, marks))
            rows.add(row)
            card.addView(row)
        }

        code.textSize = 20f
        code.gravity = Gravity.CENTER
        code.setTextColor(screen.getColor(R.color.ink))
        code.setPadding(0, screen.dp(14), 0, screen.dp(6))
        card.addView(code)

        confirm.text = "确认支付"
        confirm.textSize = 16f
        confirm.setTextColor(screen.resources.getColorStateList(R.color.button_text))
        confirm.setBackgroundResource(R.drawable.button_dark)
        confirm.setOnClickListener(ConfirmClick(dialog))

        render()

        val grid = GridLayout(screen)
        grid.columnCount = 3
        for (i in 1..9) {
            val key = padKey(i.toString())
            key.setOnClickListener(DigitClick(i.toString()))
            grid.addView(key, params((i - 1) % 3, (i - 1) / 3))
        }
        val cancel = padKey("取消")
        cancel.textSize = 14f
        cancel.setTextColor(screen.getColor(R.color.sub))
        cancel.setOnClickListener(object : View.OnClickListener {
            override fun onClick(v: View?) {
                dialog.dismiss()
            }
        })
        grid.addView(cancel, params(0, 3))
        val zero = padKey("0")
        zero.setOnClickListener(DigitClick("0"))
        grid.addView(zero, params(1, 3))
        val erase = padKey("删除")
        erase.textSize = 14f
        erase.setTextColor(screen.getColor(R.color.sub))
        erase.setOnClickListener(EraseClick())
        grid.addView(erase, params(2, 3))
        card.addView(grid)

        val submit = LinearLayout.LayoutParams(-1, screen.dp(46))
        submit.topMargin = screen.dp(14)
        card.addView(confirm, submit)

        dialog.setContentView(card)
        dialog.show()
        val window = dialog.window
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent)
            window.setLayout((screen.resources.displayMetrics.widthPixels * 0.9f).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun padKey(text: String): TextView {
        val key = TextView(screen)
        key.text = text
        key.textSize = 19f
        key.gravity = Gravity.CENTER
        key.setTextColor(screen.getColor(R.color.ink))
        key.setBackgroundResource(R.drawable.field)
        return key
    }

    private fun params(column: Int, row: Int): GridLayout.LayoutParams {
        val params = GridLayout.LayoutParams()
        params.columnSpec = GridLayout.spec(column, 1f)
        params.rowSpec = GridLayout.spec(row, 1f)
        params.width = 0
        params.height = screen.dp(50)
        params.setMargins(screen.dp(4), screen.dp(4), screen.dp(4), screen.dp(4))
        return params
    }

    private fun render() {
        val builder = StringBuilder()
        for (i in 0 until 6) {
            if (i > 0) builder.append("  ")
            builder.append(if (i < digits.length) "●" else "○")
        }
        code.text = builder.toString()
        confirm.isEnabled = digits.length == 6
    }

    private inner class DigitClick(private val digit: String) : View.OnClickListener {
        override fun onClick(v: View?) {
            if (digits.length >= 6) return
            digits += digit
            render()
        }
    }

    private inner class EraseClick : View.OnClickListener {
        override fun onClick(v: View?) {
            if (digits.isEmpty()) return
            digits = digits.substring(0, digits.length - 1)
            render()
        }
    }

    private inner class MethodClick(
        private val index: Int,
        private val rows: ArrayList<TextView>,
        private val names: Array<String>,
        private val marks: Array<String>
    ) : View.OnClickListener {
        override fun onClick(v: View?) {
            for (i in 0 until rows.size) rows[i].text = (if (i == index) marks[0] else marks[1]) + names[i]
        }
    }

    private inner class ConfirmClick(private val dialog: Dialog) : View.OnClickListener {
        override fun onClick(v: View?) {
            dialog.dismiss()
            screen.submit(object : Job<Order>() {
                override fun run(): Order = Api.orderAction(screen.session.token, order.id, "pay")

                override fun done(value: Order) {
                    screen.toast("支付成功，等待卖家发货")
                    onPaid?.run()
                }

                override fun failed(message: String) {
                    screen.toast(message)
                }
            })
        }
    }
}
