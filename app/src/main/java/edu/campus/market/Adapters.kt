package edu.campus.market

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

interface EndListener {
    fun onEnd()
}

class GoodsAdapter(
    private val page: Screen,
    private val items: MutableList<Good>,
    private val end: EndListener?,
    private val showSeller: Boolean = true
) : RecyclerView.Adapter<GoodsAdapter.Holder>() {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val photo: ImageView = view.findViewById(R.id.photo)
        val soldStamp: View = view.findViewById(R.id.soldStamp)
        val title: TextView = view.findViewById(R.id.title)
        val price: TextView = view.findViewById(R.id.price)
        val tags: TextView = view.findViewById(R.id.tags)
        val time: TextView = view.findViewById(R.id.time)
        val seller: View = view.findViewById(R.id.cardSeller)
        val owner: TextView = view.findViewById(R.id.owner)
        val avatar: ImageView = view.findViewById(R.id.avatar)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.card, parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val good = items[position]
        holder.photo.contentDescription = good.title
        holder.title.text = good.title
        holder.price.text = "¥" + money(good.price)
        val interest = if (good.wants > 0) " · ${good.wants} 人想要" else ""
        holder.time.text = page.publishTime(good.created) + interest
        holder.seller.visibility = if (showSeller) View.VISIBLE else View.GONE
        if (showSeller) {
            holder.owner.text = good.ownerNickname ?: good.owner
            page.avatar(holder.avatar, good.owner)
        }
        val sold = good.soldOut()
        holder.soldStamp.visibility = if (sold) View.VISIBLE else View.GONE
        holder.tags.text = good.quality.orEmpty()
        holder.tags.visibility = if (good.quality.isNullOrEmpty()) View.GONE else View.VISIBLE
        page.picture(holder.photo, good.id, 0, false, good.revision, thumbnail = true)
        holder.itemView.setOnClickListener(object : View.OnClickListener {
            override fun onClick(v: View?) {
                page.open(Detail::class.java, good)
            }
        })
        if (end != null && position == items.size - 1) end.onEnd()
    }
}

class GoodsRowAdapter(
    private val page: Screen,
    private val items: MutableList<Good>
) : RecyclerView.Adapter<GoodsRowAdapter.Holder>() {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val photo: ImageView = view.findViewById(R.id.photo)
        val title: TextView = view.findViewById(R.id.title)
        val price: TextView = view.findViewById(R.id.price)
        val state: TextView = view.findViewById(R.id.state)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.row_goods, parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val good = items[position]
        holder.title.text = good.title
        holder.price.text = "¥" + money(good.price)
        holder.state.text = good.displayState()
        page.picture(holder.photo, good.id, 0, false, good.revision, thumbnail = true)
        holder.itemView.setOnClickListener(object : View.OnClickListener {
            override fun onClick(v: View?) {
                page.open(Detail::class.java, good)
            }
        })
    }
}

class ThreadsAdapter(
    private val page: Screen,
    private val items: List<Any>
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val HEADER = 0
        private const val ROW = 1
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val avatar: ImageView = view.findViewById(R.id.avatar)
        val title: TextView = view.findViewById(R.id.title)
        val badge: TextView = view.findViewById(R.id.badge)
        val last: TextView = view.findViewById(R.id.last)
        val time: TextView = view.findViewById(R.id.time)
        val unread: TextView = view.findViewById(R.id.unread)
    }

    class HeaderHolder(val text: TextView) : RecyclerView.ViewHolder(text)

    override fun getItemViewType(position: Int): Int = if (items[position] is String) HEADER else ROW

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType == HEADER) {
            val text = TextView(parent.context)
            text.setTextColor(parent.context.getColor(R.color.sub))
            text.textSize = 12f
            text.setPadding(28, 26, 28, 12)
            return HeaderHolder(text)
        }
        return Holder(LayoutInflater.from(parent.context).inflate(R.layout.row_thread, parent, false))
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is HeaderHolder) {
            holder.text.text = items[position] as String
            return
        }
        val item = items[position] as Conversation
        val row = holder as Holder
        val peer = if (item.buyer == page.session.user) item.owner else item.buyer
        val peerName = item.peerNickname?.takeIf { it.isNotBlank() }
            ?: (if (peer == item.owner) item.item.ownerNickname else null) ?: peer
        row.title.text = peerName
        page.avatar(row.avatar, peer)
        row.last.text = item.body
        row.time.text = if (item.lastAt > 0) page.listTime(item.lastAt) else "较早"
        if (item.newReviews > 0) {
            row.badge.visibility = View.VISIBLE
            row.badge.text = "有新的交易评价"
            row.badge.setTextColor(holder.itemView.context.getColor(R.color.success))
        } else if (item.orderState == "已完成") {
            row.badge.visibility = View.VISIBLE
            row.badge.text = "交易成功"
            row.badge.setTextColor(holder.itemView.context.getColor(R.color.success))
        } else {
            row.badge.visibility = View.GONE
        }
        if (item.unread > 0) {
            row.unread.visibility = View.VISIBLE
            row.unread.text = if (item.unread > 99) "99+" else item.unread.toString()
        } else {
            row.unread.visibility = View.GONE
        }
        row.itemView.setOnClickListener(object : View.OnClickListener {
            override fun onClick(v: View?) {
                val intent = Intent(page, Chat::class.java)
                intent.putExtra("good", item.item)
                intent.putExtra("buyer", item.buyer)
                intent.putExtra("peerName", peerName)
                page.startActivity(intent)
            }
        })
    }
}

class MessagesAdapter(
    private val page: Screen,
    private val items: List<Message>,
    private val peerRead: Int
) : RecyclerView.Adapter<MessagesAdapter.Holder>() {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val row: LinearLayout = view.findViewById(R.id.row)
        val line: LinearLayout = view.findViewById(R.id.line)
        val time: TextView = view.findViewById(R.id.time)
        val bubble: TextView = view.findViewById(R.id.bubble)
        val receipt: TextView = view.findViewById(R.id.receipt)
        val avatarStart: ImageView = view.findViewById(R.id.avatarStart)
        val avatarEnd: ImageView = view.findViewById(R.id.avatarEnd)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.row_message, parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val message = items[position]
        val mine = message.sender == page.session.user
        holder.avatarStart.visibility = if (mine) View.GONE else View.VISIBLE
        holder.avatarEnd.visibility = if (mine) View.VISIBLE else View.GONE
        page.avatar(if (mine) holder.avatarEnd else holder.avatarStart, message.sender)
        holder.bubble.maxWidth = minOf(page.dp(270), (page.resources.displayMetrics.widthPixels - page.dp(110)).coerceAtLeast(page.dp(120)))
        holder.bubble.text = message.body
        holder.bubble.setTextColor(holder.itemView.context.getColor(R.color.ink))
        holder.bubble.setBackgroundResource(if (mine) R.drawable.bubble_me else R.drawable.bubble_other)
        holder.line.gravity = if (mine) Gravity.END else Gravity.START

        var showTime = position == 0
        if (position > 0 && message.at > 0 && items[position - 1].at > 0 && message.at - items[position - 1].at > 5 * 60000L) showTime = true
        holder.time.visibility = if (showTime && message.at > 0) View.VISIBLE else View.GONE
        if (message.at > 0) holder.time.text = pageChatTime(message.at)

        if (mine && peerRead > 0 && message.id <= peerRead) {
            holder.receipt.visibility = View.VISIBLE
            holder.receipt.text = "已读"
            holder.receipt.gravity = Gravity.END
        } else {
            holder.receipt.visibility = View.GONE
        }
    }

    private fun pageChatTime(at: Long): String = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(at))
}

class ReviewsAdapter(private val items: List<Review>) : RecyclerView.Adapter<ReviewsAdapter.Holder>() {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val rating: TextView = view.findViewById(R.id.reviewRating)
        val author: TextView = view.findViewById(R.id.reviewAuthor)
        val time: TextView = view.findViewById(R.id.reviewTime)
        val body: TextView = view.findViewById(R.id.reviewBody)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.row_review, parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val review = items[position]
        holder.rating.text = review.rating
        holder.rating.setTextColor(if (review.rating == "好评") holder.itemView.context.getColor(R.color.success) else holder.itemView.context.getColor(R.color.sub))
        holder.author.text = review.authorName ?: review.author
        holder.time.text = java.text.SimpleDateFormat("MM-dd", java.util.Locale.CHINA).format(java.util.Date(review.at))
        holder.body.text = if (review.body.isEmpty()) "（未填写评价内容）" else review.body
    }
}

/** 预约、订单等纯文本列表，避免为一次性页面再造布局。 */
class TextRowAdapter(private val items: List<String>) : RecyclerView.Adapter<TextRowAdapter.Holder>() {

    class Holder(val text: TextView) : RecyclerView.ViewHolder(text)

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): Holder {
        val view = TextView(parent.context)
        view.setTextColor(parent.context.getColor(R.color.ink))
        view.textSize = 14f
        view.setLineSpacing(0f, 1.25f)
        view.setPadding(24, 26, 24, 26)
        view.setBackgroundColor(parent.context.getColor(R.color.surface))
        return Holder(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.text.text = items[position]
    }
}
