package edu.campus.market

import android.graphics.Color
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.gson.reflect.TypeToken

private val shape = object : TypeToken<Map<String, List<String>>>() {}.type

internal fun attributes(json: String?): Map<String, List<String>> =
    runCatching { gson.fromJson<Map<String,List<String>>>(json, shape).orEmpty() }.getOrDefault(emptyMap())

internal val attributeLabels = linkedMapOf(
    "brand" to "品牌", "model" to "型号", "game" to "游戏名称", "platform" to "平台",
    "work" to "作品", "role" to "角色", "clothing" to "服饰分类", "sizes" to "尺码",
    "set" to "是否套装", "style" to "款式"
)

internal fun Screen.chips(row:LinearLayout,options:List<Pair<String,String>>,selected:Set<String>,choose:(String)->Unit) {
    row.removeAllViews()
    for ((id,name) in options) {
        row.addView(TextView(this).apply {
            text=name
            textSize=14f
            minHeight=dp(44)
            gravity=Gravity.CENTER
            setPadding(dp(12),dp(5),dp(12),dp(5))
            setBackgroundResource(R.drawable.chip_bg)
            isSelected=id in selected
            setTextColor(if (isSelected) Color.WHITE else getColor(R.color.ink))
            setOnClickListener { choose(id) }
            MarketMotion.press(this)
        },LinearLayout.LayoutParams(-2,-2).apply {marginEnd=dp(7)})
    }
}
internal fun Screen.chipScroll(parent:LinearLayout):LinearLayout {
    val scroll=HorizontalScrollView(this).apply {isHorizontalScrollBarEnabled=false}
    val row=LinearLayout(this)
    scroll.addView(row)
    parent.addView(scroll,LinearLayout.LayoutParams(-1,-2))
    return row
}
