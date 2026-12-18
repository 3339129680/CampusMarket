package edu.campus.market

/** 编辑页只有一个输入框。列表和订单仍使用最多 60 个 UTF-16 单元的摘要。 */
internal data class ListingText(val title: String, val description: String) {
    val summaryOnly: Boolean
        get() = description.length > 60 && title.endsWith("…") && title == summary(description)

    fun combined(): String = when {
        title.isBlank() || summaryOnly -> description
        description.isBlank() || title == description -> title
        else -> "$title\n$description"
    }

    companion object {
        private fun summary(line: String): String {
            if (line.length <= 60) return line
            val end = if (line[58].isHighSurrogate()) 58 else 59
            return line.substring(0, end).trimEnd() + "…"
        }

        fun fromInput(input: String): ListingText {
            val text = input.trim()
            val first = text.substringBefore('\n').trimEnd()
            val title = summary(first)
            // 单行也能发布。长首行保留全文，列表才显示省略号。
            val description = if (first.length > 60) text else text.substringAfter('\n', title).trim()
            return ListingText(title, description)
        }
    }
}
