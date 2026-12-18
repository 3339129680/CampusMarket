package edu.campus.market

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.Dialog
import android.app.TimePickerDialog
import android.content.DialogInterface
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.Calendar

class Detail : Screen() {
    private lateinit var good: Good
    private var seller: UserInfo? = null
    private val comments = ArrayList<Comment>()
    private var commentsLoaded = false
    private var replyTo = 0
    private var replyName = ""

    private val path: String get() = "/goods/" + good.id

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.detail)
        good = item()
        bind()
        render()
        loadComments()
        loadSeller()
        markViewed()
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun bind() {
        v<View>(R.id.back).setOnClickListener(BackClick())
        v<LinearLayout>(R.id.searchPill).setOnClickListener(SearchClick())
        v<View>(R.id.actions).setOnClickListener { anchor ->
            val popup = android.widget.PopupMenu(this, anchor)
            fun action(title: String, listener: View.OnClickListener) {
                popup.menu.add(title).setOnMenuItemClickListener {
                    listener.onClick(anchor)
                    true
                }
            }
            action("分享", ShareClick())
            action("卖同款", SellSameClick())
            if (!mine(good)) action("举报", ReportClick())
            popup.show()
        }
        v<LinearLayout>(R.id.sellerRow).setOnClickListener(SellerClick())
        v<LinearLayout>(R.id.sellerCard).setOnClickListener(SellerClick())
        v<Button>(R.id.followBtn).setOnClickListener(FollowClick())
        v<Button>(R.id.chat).setOnClickListener(ChatClick())
        v<Button>(R.id.buy).setOnClickListener(BuyClick())
        v<LinearLayout>(R.id.commentBtn).setOnClickListener(CommentJump())
        v<LinearLayout>(R.id.favBtn).setOnClickListener(FavClick())
        v<TextView>(R.id.meta).setOnClickListener(WantClick())
        v<TextView>(R.id.bannerAction).setOnClickListener(BannerClick())
        v<Button>(R.id.commentSend).setOnClickListener(SendComment())
        val quality = v<TextView>(R.id.quality)
        quality.setBackgroundResource(R.drawable.badge_credit)
        quality.setPadding(dp(6), dp(2), dp(6), dp(2))
    }

    private fun markViewed() {
        if (mine(good)) return
        submit(object : Job<Int>() {
            override fun run(): Int = Api.view(session.token, good.id)

            override fun done(value: Int) {
                good = good.copy(views = value)
                updateMeta()
            }
        })
    }

    private fun reload() {
        submit(object : Job<Good>() {
            override fun run(): Good = gson.fromJson(Api.call(path, session.token, null), Good::class.java)

            override fun done(value: Good) {
                good = value
                render()
            }

            override fun failed(message: String) {
                toast("商品未刷新，显示的是本地缓存")
            }
        })
    }

    private fun loadSeller() {
        submit(object : Job<UserInfo>() {
            override fun run(): UserInfo = Api.user(session.token, good.owner)

            override fun done(value: UserInfo) {
                seller = value
                renderSeller()
            }
        })
    }

    private fun render() {
        v<TextView>(R.id.price).text = "¥" + money(good.price)
        val quality = v<TextView>(R.id.quality)
        quality.text = good.quality.orEmpty()
        quality.visibility = if (good.quality.isNullOrBlank()) View.GONE else View.VISIBLE
        val copy = ListingText(good.title, good.description)
        v<TextView>(R.id.title).apply {
            text = good.title
            visibility = if (copy.summaryOnly) View.GONE else View.VISIBLE
        }
        val description = v<TextView>(R.id.description)
        val text = listOfNotNull(good.description.takeUnless { it == good.title },
            if (good.blocked != 0) "下架原因：" + good.reason.orEmpty() else null).joinToString("\n")
        description.text = text
        description.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        val metadata = attributes(good.attributesJson).toMutableMap()
        good.work?.takeIf(String::isNotBlank)?.let { metadata.putIfAbsent("work", listOf(it)) }
        good.role?.takeIf(String::isNotBlank)?.let { metadata.putIfAbsent("role", listOf(it)) }
        val rows = attributeLabels.mapNotNull { (key, label) ->
            metadata[key]?.takeIf { it.isNotEmpty() }?.let { "$label　" + it.joinToString("、") }
        }
        v<LinearLayout>(R.id.detailAttributes).apply {
            removeAllViews()
            visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
            for (line in rows) addView(TextView(this@Detail).apply {
                this.text = line
                textSize = 13f
                setTextColor(getColor(R.color.sub))
                setPadding(0, dp(3), 0, dp(3))
            })
        }
        v<TextView>(R.id.fieldQuality).text = good.quality ?: "未注明"
        v<TextView>(R.id.fieldState).text = good.displayState()
        v<TextView>(R.id.searchHint).text = good.title
        updateMeta()
        renderSeller()
        buildPhotos()
        val owner = mine(good)
        v<Button>(R.id.buy).visibility = if (!owner && good.available()) View.VISIBLE else View.GONE
        v<Button>(R.id.chat).text = if (owner) "买家会话" else "聊一聊"
        v<Button>(R.id.chat).visibility = View.VISIBLE
        updateFav()
        v<TextView>(R.id.commentCount).text = if (comments.isEmpty()) "留言" else comments.size.toString()
        v<TextView>(R.id.favCount).text = if (good.favCount > 0) good.favCount.toString() else "收藏"
    }

    private fun updateMeta() {
        val parts = ArrayList<String>()
        parts.add(if (good.shipping == 1) "包邮" else "校内自提")
        parts.add(good.wants.toString() + "人想要")
        parts.add(good.views.toString() + "人浏览")
        v<TextView>(R.id.meta).text = parts.joinToString(" · ") + if (good.wanted) "（已想要）" else ""
    }

    private fun renderSeller() {
        val name = good.ownerNickname ?: good.owner
        val credit = good.ownerCredit ?: "极好"
        avatar(v<ImageView>(R.id.sellerAvatar), good.owner)
        avatar(v<ImageView>(R.id.sellerAvatar2), good.owner)
        v<TextView>(R.id.owner).text = name
        v<TextView>(R.id.owner2).text = name
        v<TextView>(R.id.credit).text = "卖家信用" + credit
        v<TextView>(R.id.credit2).text = "卖家信用" + credit
        val seenAt = seller?.lastSeen ?: good.ownerSeen
        val seen = seenText(seenAt)
        val area = if (good.area.isEmpty()) "本校" else good.area
        v<TextView>(R.id.seen).text = seen + " | " + area
        v<TextView>(R.id.seen2).text = seen + " | " + area
        val follow = v<Button>(R.id.followBtn)
        val owner = mine(good)
        follow.visibility = if (owner) View.GONE else View.VISIBLE
        val followed = seller?.followed == true
        follow.text = if (followed) "已关注" else "+ 关注"
        follow.setTextColor(if (followed) getColor(R.color.sub) else getColor(R.color.ink))
    }

    private fun seenText(at: Long): String {
        if (at <= 0) return "刚刚来过"
        val minutes = (System.currentTimeMillis() - at) / 60000L
        return when {
            minutes < 1 -> "刚刚来过"
            minutes < 60 -> minutes.toString() + "分钟前来过"
            minutes < 60 * 24 -> (minutes / 60).toString() + "小时前来过"
            else -> (minutes / (60 * 24)).toString() + "天前来过"
        }
    }

    private fun updateFav() {
        val saved = cache.favorites(session.user).any { it.id == good.id }
        v<TextView>(R.id.favCount).text = if (good.favCount > 0) good.favCount.toString() else if (saved) "已收藏" else "收藏"
        v<ImageView>(R.id.favIcon).setColorFilter(if (saved) getColor(R.color.accent) else getColor(R.color.ink))
    }

    private fun buildPhotos() {
        val box = v<LinearLayout>(R.id.photoBox)
        box.removeAllViews()
        val count = good.photoCount.coerceAtLeast(1).coerceAtMost(6)
        val total = resources.displayMetrics.widthPixels - dp(24)
        val first = ImageView(this)
        first.layoutParams = LinearLayout.LayoutParams(total, (total * 1.15f).toInt())
        first.scaleType = ImageView.ScaleType.CENTER_CROP
        first.setBackgroundResource(R.drawable.loading_block)
        picture(first, good.id, 0, false, good.revision, fadeIn = true)
        first.setOnClickListener(PhotoClick(0))
        box.addView(first)
        if (count <= 1) return
        val small = (total - dp(6)) / 2
        var row: LinearLayout? = null
        for (i in 1 until count) {
            if ((i - 1) % 2 == 0) {
                row = LinearLayout(this)
                row.orientation = LinearLayout.HORIZONTAL
                val params = LinearLayout.LayoutParams(-1, -2)
                params.topMargin = dp(6)
                box.addView(row, params)
            }
            val image = ImageView(this)
            val params = LinearLayout.LayoutParams(small, small)
            if ((i - 1) % 2 == 1) params.leftMargin = dp(6)
            image.layoutParams = params
            image.scaleType = ImageView.ScaleType.CENTER_CROP
            image.setBackgroundResource(R.drawable.loading_block)
            picture(image, good.id, i, false, good.revision, fadeIn = true)
            image.setOnClickListener(PhotoClick(i))
            row?.addView(image)
        }
    }

    private inner class PhotoClick(private val index: Int) : View.OnClickListener {
        override fun onClick(view: View?) {
            preview(index)
        }
    }

    private fun preview(start: Int) {
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setBackgroundColor(Color.BLACK)
        val image = ImageView(this)
        image.scaleType = ImageView.ScaleType.FIT_CENTER
        image.contentDescription = good.title
        val caption = TextView(this)
        caption.gravity = Gravity.CENTER
        caption.setTextColor(Color.WHITE)
        caption.textSize = 14f
        caption.setPadding(0, dp(10), 0, dp(20))
        box.addView(image, LinearLayout.LayoutParams(-1, 0, 1f))
        box.addView(caption)
        val count = good.photoCount.coerceAtLeast(1)
        var at = start.coerceIn(0, count - 1)
        renderPreview(image, caption, at)
        var down = 0f
        image.setOnTouchListener(object : View.OnTouchListener {
            override fun onTouch(view: View?, event: MotionEvent): Boolean {
                if (event.action == MotionEvent.ACTION_DOWN) down = event.x
                if (event.action == MotionEvent.ACTION_UP) {
                    val dx = event.x - down
                    if (Math.abs(dx) < 40f) {
                        dialog.dismiss()
                    } else {
                        at = (at + (if (dx < 0) 1 else -1) + count) % count
                        renderPreview(image, caption, at)
                    }
                }
                return true
            }
        })
        dialog.setContentView(box)
        dialog.show()
    }

    private fun renderPreview(image: ImageView, caption: TextView, index: Int) {
        picture(image, good.id, index, true, good.revision)
        caption.text = (index + 1).toString() + " / " + good.photoCount.coerceAtLeast(1) + "　左右滑动切换，点按关闭"
    }

    private fun loadComments() {
        val box = v<LinearLayout>(R.id.commentList)
        if (!commentsLoaded) {
            box.removeAllViews()
            box.addView(View(this).apply {
                setBackgroundResource(R.drawable.loading_block)
                layoutParams = LinearLayout.LayoutParams(-1, dp(36))
            })
        }
        submit(object : Job<List<Comment>>() {
            override fun run(): List<Comment> = Api.comments(session.token, good.id)

            override fun done(value: List<Comment>) {
                comments.clear()
                for (item in value) comments.add(item)
                renderComments()
                if (!commentsLoaded && value.isNotEmpty()) reveal(box)
                commentsLoaded = true
            }

            override fun failed(message: String) {
                if (commentsLoaded) return
                box.removeAllViews()
                box.addView(TextView(this@Detail).apply {
                    setTextColor(getColor(R.color.sub))
                    notice(this, "留言加载失败，点击重试", ::loadComments)
                })
            }
        })
    }

    private fun renderComments() {
        val box = v<LinearLayout>(R.id.commentList)
        box.removeAllViews()
        v<TextView>(R.id.commentsTitle).text = "留言 " + comments.size
        v<TextView>(R.id.commentCount).text = if (comments.isEmpty()) "留言" else comments.size.toString()
        if (comments.isEmpty()) {
            val empty = TextView(this)
            empty.text = "还没有留言，问问卖家细节吧"
            empty.setTextColor(getColor(R.color.sub))
            empty.textSize = 12f
            empty.setPadding(0, dp(4), 0, dp(8))
            box.addView(empty)
            return
        }
        for (item in comments) {
            if (item.parent != 0) continue
            box.addView(commentRow(item))
        }
    }

    private fun commentRow(item: Comment): View {
        val row = layoutInflater.inflate(R.layout.row_comment, v<LinearLayout>(R.id.commentList), false)
        avatar(row.findViewById(R.id.cAvatar), item.author)
        row.findViewById<TextView>(R.id.cName).text = item.authorName ?: item.author
        row.findViewById<TextView>(R.id.cTime).text = chatTime(item.at)
        row.findViewById<TextView>(R.id.cBody).text = item.body
        val reply = row.findViewById<TextView>(R.id.cReply)
        reply.setOnClickListener(ReplyClick(item))
        val remove = row.findViewById<TextView>(R.id.cDelete)
        remove.visibility = if (item.canDelete) View.VISIBLE else View.GONE
        remove.setOnClickListener(DeleteClick(item))
        val replies = row.findViewById<LinearLayout>(R.id.cReplies)
        for (child in comments) {
            if (child.parent != item.id) continue
            replies.visibility = View.VISIBLE
            replies.addView(replyRow(child))
        }
        return row
    }

    private fun replyRow(item: Comment): TextView {
        val text = TextView(this)
        text.text = (item.authorName ?: item.author) + "：" + item.body
        text.textSize = 12f
        text.setTextColor(getColor(R.color.chip_text))
        text.setLineSpacing(0f, 1.2f)
        text.setPadding(0, dp(3), 0, dp(3))
        return text
    }

    private inner class ReplyClick(private val item: Comment) : View.OnClickListener {
        override fun onClick(view: View?) {
            replyTo = item.id
            replyName = item.authorName ?: item.author
            val hint = v<TextView>(R.id.replyHint)
            hint.visibility = View.VISIBLE
            hint.text = "回复 @" + replyName + "（点此取消）"
            hint.setOnClickListener(CancelReply())
            v<EditText>(R.id.commentInput).requestFocus()
        }
    }

    private inner class CancelReply : View.OnClickListener {
        override fun onClick(view: View?) {
            replyTo = 0
            replyName = ""
            v<TextView>(R.id.replyHint).visibility = View.GONE
        }
    }

    private inner class DeleteClick(private val item: Comment) : View.OnClickListener {
        override fun onClick(view: View?) {
            AlertDialog.Builder(this@Detail).setTitle("删除这条留言？")
                .setNegativeButton("返回", null)
                .setPositiveButton("删除", object : DialogInterface.OnClickListener {
                    override fun onClick(dialog: DialogInterface?, which: Int) {
                        submit(object : Job<Boolean>() {
                            override fun run(): Boolean = Api.removeComment(session.token, good.id, item.id)

                            override fun done(value: Boolean) {
                                if (replyTo == item.id) {
                                    replyTo = 0
                                    v<TextView>(R.id.replyHint).visibility = View.GONE
                                }
                                loadComments()
                            }

                            override fun failed(message: String) {
                                toast(message)
                            }
                        })
                    }
                }).show()
        }
    }

    private inner class SendComment : View.OnClickListener {
        override fun onClick(view: View?) {
            val input = v<EditText>(R.id.commentInput)
            val text = input.text.toString().trim()
            if (text.isEmpty()) {
                toast("留言不能为空")
                return
            }
            val parent = replyTo
            val button = v<Button>(R.id.commentSend)
            button.isEnabled = false
            submit(object : Job<Boolean>() {
                override fun run(): Boolean = Api.addComment(session.token, good.id, text, parent)

                override fun done(value: Boolean) {
                    button.isEnabled = true
                    input.setText("")
                    replyTo = 0
                    v<TextView>(R.id.replyHint).visibility = View.GONE
                    loadComments()
                }

                override fun failed(message: String) {
                    button.isEnabled = true
                    toast(message)
                }
            })
        }
    }

    private inner class CommentJump : View.OnClickListener {
        override fun onClick(view: View?) {
            val title = v<TextView>(R.id.commentsTitle)
            v<ScrollView>(R.id.scroll).post(object : Runnable {
                override fun run() {
                    v<ScrollView>(R.id.scroll).smoothScrollTo(0, title.top)
                }
            })
        }
    }

    private inner class BackClick : View.OnClickListener {
        override fun onClick(view: View?) {
            finish()
        }
    }

    private inner class SearchClick : View.OnClickListener {
        override fun onClick(view: View?) {
            startActivity(Intent(this@Detail, Search::class.java))
        }
    }

    private inner class SellSameClick : View.OnClickListener {
        override fun onClick(view: View?) {
            val intent = Intent(this@Detail, Publish::class.java)
            intent.putExtra("category", good.category)
            intent.putExtra("categoryId", good.categoryId)
            startActivity(intent)
        }
    }

    private inner class ReportClick : View.OnClickListener {
        override fun onClick(view: View?) {
            report()
        }
    }

    private inner class ShareClick : View.OnClickListener {
        override fun onClick(view: View?) {
            val intent = Intent(Intent.ACTION_SEND)
            intent.type = "text/plain"
            intent.putExtra(Intent.EXTRA_TEXT, getString(R.string.share_listing, good.title, money(good.price), getString(R.string.app_name)))
            startActivity(Intent.createChooser(intent, "分享宝贝"))
        }
    }

    private inner class SellerClick : View.OnClickListener {
        override fun onClick(view: View?) {
            startActivity(Intent(this@Detail, UserProfile::class.java).putExtra("name", good.owner))
        }
    }

    private inner class FollowClick : View.OnClickListener {
        override fun onClick(view: View?) {
            if (mine(good)) return
            val button = v<Button>(R.id.followBtn)
            button.isEnabled = false
            submit(object : Job<FollowState>() {
                override fun run(): FollowState = Api.follow(session.token, good.owner)

                override fun done(value: FollowState) {
                    button.isEnabled = true
                    button.text = if (value.following) "已关注" else "+ 关注"
                    button.setTextColor(if (value.following) getColor(R.color.sub) else getColor(R.color.ink))
                    toast(if (value.following) "已关注卖家" else "已取消关注")
                }

                override fun failed(message: String) {
                    button.isEnabled = true
                    toast(message)
                }
            })
        }
    }

    private inner class ChatClick : View.OnClickListener {
        override fun onClick(view: View?) {
            if (mine(good)) {
                chooseThread()
            } else {
                startActivity(Intent(this@Detail, Chat::class.java).putExtra("good", good).putExtra("buyer", session.user))
            }
        }
    }

    private inner class BuyClick : View.OnClickListener {
        override fun onClick(view: View?) {
            if (!good.available()) {
                toast("商品当前不可购买")
                return
            }
            open(ConfirmBuy::class.java, good)
        }
    }

    private inner class FavClick : View.OnClickListener {
        override fun onClick(view: View?) {
            toggleFavorite()
        }
    }

    private inner class WantClick : View.OnClickListener {
        override fun onClick(view: View?) {
            if (mine(good)) return
            if (!good.available()) {
                toast("商品当前不可想要")
                return
            }
            toggleWant()
        }
    }

    private inner class BannerClick : View.OnClickListener {
        override fun onClick(view: View?) {
            toast("本校面交：建议在图书馆、宿舍楼下等公共区域交易")
        }
    }

    private fun toggleFavorite() {
        val saved = cache.favorites(session.user).any { it.id == good.id }
        val add = if (saved) emptyList<Int>() else listOf(good.id)
        val remove = if (saved) listOf(good.id) else emptyList<Int>()
        submit(object : Job<List<Good>>() {
            override fun run(): List<Good> = cache.syncFavorites(session, add, remove)

            override fun done(value: List<Good>) {
                good = good.copy(favCount = (good.favCount + (if (saved) -1 else 1)).coerceAtLeast(0))
                updateFav()
                MarketMotion.pop(v(R.id.favIcon), peak = if (saved) 1.04f else 1.24f, tilt = if (saved) 0f else 12f)
                toast(if (saved) "已取消收藏" else "已加入收藏")
            }

            override fun failed(message: String) {
                toast(message)
            }
        })
    }

    private fun toggleWant() {
        submit(object : Job<com.google.gson.JsonObject>() {
            override fun run(): com.google.gson.JsonObject = Api.want(good.id, session.token)

            override fun done(value: com.google.gson.JsonObject) {
                good = good.copy(wants = value.get("wants").asInt, wanted = value.get("wanted").asBoolean)
                updateMeta()
            }

            override fun failed(message: String) {
                toast(message)
            }
        })
    }

    private fun report() {
        val reasons = arrayOf("虚假信息", "违禁物品", "价格欺诈", "骚扰", "其他")
        AlertDialog.Builder(this).setTitle("举报该商品").setItems(reasons, object : DialogInterface.OnClickListener {
            override fun onClick(dialog: DialogInterface?, which: Int) {
                askDetail(reasons[which])
            }
        }).show()
    }

    private fun askDetail(reason: String) {
        val input = EditText(this)
        input.hint = "补充说明（选填）"
        input.setSingleLine(false)
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        box.addView(input)
        AlertDialog.Builder(this).setTitle("举报：" + reason).setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("提交", object : DialogInterface.OnClickListener {
                override fun onClick(dialog: DialogInterface?, which: Int) {
                    submitReport(reason, input.text.toString().trim())
                }
            }).show()
    }

    private fun submitReport(reason: String, detail: String) {
        submit(object : Job<Boolean>() {
            override fun run(): Boolean {
                Api.report(good.id, session.token, reason, detail)
                return true
            }

            override fun done(value: Boolean) {
                toast("举报已提交，管理员会尽快处理")
            }
        })
    }

    private fun chooseThread() {
        submit(object : Job<List<String>>() {
            override fun run(): List<String> {
                val array = Api.call(path + "/threads", session.token, null).asJsonArray
                val list = ArrayList<String>()
                for (i in 0 until array.size()) list.add(array.get(i).asJsonObject.get("buyer").asString)
                if (list.isEmpty()) throw IllegalStateException("还没有买家留言")
                return list
            }

            override fun done(value: List<String>) {
                val buyers = Array<String>(value.size) { value[it] }
                AlertDialog.Builder(this@Detail).setTitle("选择买家会话").setItems(buyers, object : DialogInterface.OnClickListener {
                    override fun onClick(dialog: DialogInterface?, which: Int) {
                        startActivity(Intent(this@Detail, Chat::class.java).putExtra("good", good).putExtra("buyer", buyers[which]))
                    }
                }).show()
            }

            override fun failed(message: String) {
                val cached = cache.threads(session.user, good.id)
                if (cached.isEmpty()) {
                    toast(message)
                } else {
                    val buyers = Array<String>(cached.size) { cached[it] }
                    AlertDialog.Builder(this@Detail).setTitle("选择买家会话（本地）").setItems(buyers, object : DialogInterface.OnClickListener {
                        override fun onClick(dialog: DialogInterface?, which: Int) {
                            startActivity(Intent(this@Detail, Chat::class.java).putExtra("good", good).putExtra("buyer", buyers[which]))
                        }
                    }).show()
                }
            }
        })
    }


}


class Chat : Screen() {
    private val good: Good by lazy { item() }
    private val buyer: String by lazy { intent.getStringExtra("buyer")!! }
    private val items = ArrayList<Message>()
    private var adapter: MessagesAdapter? = null
    private var order: Order? = null
    private var peerRead = 0
    private var loading = false
    private var historyLoaded = false

    private val peer: String get() = if (session.user == buyer) good.owner else buyer

    private fun path(): String = "/goods/" + good.id + "/messages?buyer=" + android.net.Uri.encode(buyer)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.chat)
        v<View>(R.id.back).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                finish()
            }
        })
        v<TextView>(R.id.peer).text = intent.getStringExtra("peerName")
            ?: (if (peer == good.owner) good.ownerNickname else null) ?: peer
        avatar(v(R.id.peerAvatar), peer)
        v<TextView>(R.id.title).text = good.title
        v<TextView>(R.id.orderPrice).text = "¥" + money(good.price)
        val location = listOfNotNull(good.area.takeIf { it.isNotBlank() }, good.displayState())
        v<TextView>(R.id.chatGoodArea).text = location.joinToString(" · ")
        picture(v(R.id.chatGoodPhoto), good.id, 0, false, good.revision)
        v<TextView>(R.id.peer).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                startActivity(Intent(this@Chat, UserProfile::class.java).putExtra("name", peer))
            }
        })
        v<ImageView>(R.id.peerAvatar).setOnClickListener { v<TextView>(R.id.peer).performClick() }
        if (!intent.hasExtra("peerName")) {
            submit(object : Job<UserInfo>() {
                override fun run(): UserInfo = Api.user(session.token, peer, visit = false)
                override fun done(value: UserInfo) {
                    v<TextView>(R.id.peer).text = value.nickname?.takeIf { it.isNotBlank() } ?: peer
                }
                override fun failed(message: String) {}
            })
        }
        v<View>(R.id.chatGood).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                open(Detail::class.java, good)
            }
        })
        v<TextView>(R.id.refresh).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                sync(null)
            }
        })
        v<Button>(R.id.send).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                val text = v<EditText>(R.id.body).text.toString().trim()
                if (text.isNotEmpty()) sync(text)
            }
        })
        val list = v<RecyclerView>(R.id.messages)
        list.layoutManager = LinearLayoutManager(this)
        adapter = MessagesAdapter(this, items, 0)
        list.adapter = adapter
        renderCache()
        historyLoaded = items.isNotEmpty()
    }

    override fun onResume() {
        super.onResume()
        if (session.token.isNotEmpty()) load()
    }

    override fun onSignal() {
        val json = session.prefs.getString("inbox:" + session.user, "[]")
        val conversations = gson.fromJson(json, Array<Conversation>::class.java)
        if (conversations.any { it.goods == good.id && it.buyer == buyer && (it.unread > 0 || it.newReviews > 0) }) load()
    }

    private fun renderCache() {
        items.clear()
        for (message in cache.history(session.user, good.id, buyer)) items.add(message)
        adapter = MessagesAdapter(this, items, peerRead)
        v<RecyclerView>(R.id.messages).adapter = adapter
    }

    private fun scrollToEnd() {
        val list = v<RecyclerView>(R.id.messages)
        if (items.isNotEmpty()) list.scrollToPosition(items.size - 1)
    }

    private class ChatData(val messages: List<Message>, val order: Order?, val peerRead: Int)

    private fun load() {
        if (loading || !v<Button>(R.id.send).isEnabled) return
        loading = true
        if (!historyLoaded) notice(v(R.id.chatLoadStatus), "正在加载消息…")
        submit(object : Job<ChatData>() {
            override fun run(): ChatData {
                val messages = Api.messages(path(), session.token, null)
                cache.remember(session.user, good.id, buyer, messages)
                acknowledge(messages)
                var found: Order? = null
                try {
                    found = Api.order(session.token, good.id, buyer)
                } catch (e: Exception) {
                    found = null
                }
                val read = Api.peerRead(session.token, good.id, buyer)
                return ChatData(messages, found, read)
            }

            override fun done(value: ChatData) {
                loading = false
                order = value.order
                val list = v<RecyclerView>(R.id.messages)
                val responsesAreCurrent = (value.messages.lastOrNull()?.id ?: 0) >= (items.lastOrNull()?.id ?: 0)
                if ((responsesAreCurrent && items != value.messages) || peerRead != value.peerRead) {
                    val manager = list.layoutManager as LinearLayoutManager
                    val atEnd = items.isEmpty() || !list.canScrollVertically(1)
                    val index = manager.findFirstVisibleItemPosition()
                    val top = manager.findViewByPosition(index)?.top ?: 0
                    if (responsesAreCurrent) {
                        items.clear()
                        items.addAll(value.messages)
                    }
                    peerRead = value.peerRead
                    adapter = MessagesAdapter(this@Chat, items, peerRead)
                    list.swapAdapter(adapter, true)
                    if (atEnd) scrollToEnd()
                    else if (index in items.indices) manager.scrollToPositionWithOffset(index, top - list.paddingTop)
                }
                if (!historyLoaded && items.isNotEmpty()) reveal(list)
                historyLoaded = true
                notice(v(R.id.chatLoadStatus), null)
                renderOrder()
            }

            override fun failed(message: String) {
                loading = false
                if (items.isEmpty()) notice(v(R.id.chatLoadStatus), "消息加载失败，点击重试", ::load)
                else toast("消息刷新失败，继续显示已加载消息")
            }
        })
    }

    private fun acknowledge(messages: List<Message>) {
        try {
            val last = messages.lastOrNull()?.id ?: return
            Api.call("/goods/" + good.id + "/read", session.token, mapOf("buyer" to buyer, "last" to last))
            refreshInbox(session)
        } catch (e: Exception) {
            // 连接恢复后，前台轮询会再同步未读状态。
        }
    }

    private fun sync(text: String?) {
        val send = v<Button>(R.id.send)
        send.isEnabled = false
        val body = if (text == null) null else {
            val map = HashMap<String, Any>()
            map["body"] = text
            map["buyer"] = buyer
            map
        }
        submit(object : Job<List<Message>>() {
            override fun run(): List<Message> {
                val messages = Api.messages(path(), session.token, body)
                cache.remember(session.user, good.id, buyer, messages)
                return messages
            }

            override fun done(value: List<Message>) {
                send.isEnabled = true
                v<EditText>(R.id.body).setText("")
                items.clear()
                items.addAll(value)
                adapter?.notifyDataSetChanged()
                if (text != null) scrollToEnd()
                load()
            }

            override fun failed(message: String) {
                send.isEnabled = true
                toast(message)
                renderCache()
            }
        })
    }

    private fun renderOrder() {
        val card = v<LinearLayout>(R.id.orderCard)
        val current = order
        if (current == null) {
            card.visibility = View.GONE
            return
        }
        card.visibility = View.VISIBLE
        v<TextView>(R.id.orderPrice).text = "¥" + money(current.price)
        v<TextView>(R.id.orderState).text = current.state
        val hint = v<TextView>(R.id.orderHint)
        val action = v<Button>(R.id.orderAction)
        val review = v<Button>(R.id.orderReview)
        action.visibility = View.VISIBLE
        review.visibility = View.GONE
        val buyerMe = session.user == current.buyer
        when (current.state) {
            "待付款" -> {
                hint.text = if (buyerMe) "下单后 24 小时内付款" else "等待买家付款"
                action.text = if (buyerMe) "去支付" else "等待付款"
                action.isEnabled = buyerMe
                action.setOnClickListener(if (buyerMe) PayClick(current) else null)
            }
            "已付款" -> {
                hint.text = if (buyerMe) "已付款，等待卖家发货" else "买家已付款，请尽快发货"
                action.text = if (buyerMe) "等待发货" else "去发货"
                action.isEnabled = !buyerMe
                action.setOnClickListener(if (!buyerMe) ShipClick(current) else null)
            }
            "已发货" -> {
                hint.text = if (buyerMe) "卖家已发货，收到后请确认收货" else "已发货，等待买家确认"
                action.text = if (buyerMe) "确认收货" else "等待确认"
                action.isEnabled = buyerMe
                action.setOnClickListener(if (buyerMe) ConfirmClick(current) else null)
            }
            "已完成" -> {
                hint.text = "交易成功，双方可各评价一次"
                action.visibility = View.GONE
                if (current.reviewCount < 2) {
                    review.visibility = View.VISIBLE
                    review.text = if (current.reviewCount == 0) "评价" else "补充评价"
                    review.setOnClickListener(ReviewClick(current))
                }
            }
            else -> card.visibility = View.GONE
        }
    }

    private inner class PayClick(private val current: Order) : View.OnClickListener {
        override fun onClick(view: View?) {
            paySheet(current)
        }
    }

    private inner class ShipClick(private val current: Order) : View.OnClickListener {
        override fun onClick(view: View?) {
            act(current, "ship", "已标记发货，等待买家确认")
        }
    }

    private inner class ConfirmClick(private val current: Order) : View.OnClickListener {
        override fun onClick(view: View?) {
            act(current, "confirm", "已确认收货，交易成功")
        }
    }

    private inner class ReviewClick(private val current: Order) : View.OnClickListener {
        override fun onClick(view: View?) {
            reviewDialog(current)
        }
    }

    private fun act(current: Order, action: String, message: String) {
        submit(object : Job<Order>() {
            override fun run(): Order = Api.orderAction(session.token, current.id, action)

            override fun done(value: Order) {
                order = value
                renderOrder()
                toast(message)
            }

            override fun failed(message: String) {
                toast(message)
            }
        })
    }

    /** 收银台与确认购买页共用一份，付款成功后刷新订单卡。 */
    private fun paySheet(current: Order) {
        PaySheet(this, current, object : Runnable {
            override fun run() {
                load()
            }
        }).show()
    }

    private fun reviewDialog(current: Order) {
        val ratings = arrayOf("好评", "中评", "差评")
        val picked = arrayOf("好评")
        val input = EditText(this)
        input.hint = "说点什么（选填，200 字以内）"
        input.maxLines = 4
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        val chips = LinearLayout(this)
        chips.orientation = LinearLayout.HORIZONTAL
        val buttons = ArrayList<TextView>()
        for (i in 0 until ratings.size) {
            val chip = TextView(this)
            chip.text = ratings[i]
            chip.setPadding(dp(12), dp(6), dp(12), dp(6))
            chip.background = getDrawable(R.drawable.chip_bg)
            chip.isSelected = i == 0
            chip.setTextColor(if (i == 0) android.graphics.Color.WHITE else getColor(R.color.chip_text))
            chip.setOnClickListener(RatingClick(i, ratings, buttons, picked))
            buttons.add(chip)
            val params = LinearLayout.LayoutParams(-2, -2)
            params.setMargins(0, 0, dp(8), 0)
            chips.addView(chip, params)
        }
        box.addView(chips)
        box.addView(input)
        AlertDialog.Builder(this).setTitle("评价本次交易").setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("提交", object : android.content.DialogInterface.OnClickListener {
                override fun onClick(dialog: android.content.DialogInterface?, which: Int) {
                    submit(object : Job<Order>() {
                        override fun run(): Order = Api.review(session.token, current.id, picked[0], input.text.toString().trim())

                        override fun done(value: Order) {
                            order = value
                            renderOrder()
                            toast(if (value.reviewCount >= 2) "已评价，双方评价均已完成" else "已评价，等待对方评价")
                        }

                        override fun failed(message: String) {
                            toast(message)
                        }
                    })
                }
            }).show()
    }

    private inner class RatingClick(private val index: Int, private val ratings: Array<String>, private val buttons: ArrayList<TextView>, private val picked: Array<String>) : View.OnClickListener {
        override fun onClick(view: View?) {
            picked[0] = ratings[index]
            for (i in 0 until buttons.size) {
                buttons[i].isSelected = i == index
                buttons[i].setTextColor(if (i == index) android.graphics.Color.WHITE else getColor(R.color.chip_text))
            }
        }
    }
}
