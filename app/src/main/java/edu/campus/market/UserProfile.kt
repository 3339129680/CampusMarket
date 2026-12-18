package edu.campus.market

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class UserProfile : CoverScreen() {
    private var name = ""
    private var info: UserInfo? = null
    private var tab = 0
    private var filter = 0
    private var loading = false
    private var changingCover = false
    private val items = ArrayList<Good>()
    private val filteredReviews = ArrayList<Review>()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.user_profile)
        setupCoverInsets()
        name = intent.getStringExtra("name").orEmpty()
        tab = state?.getInt("profileTab") ?: 0
        filter = state?.getInt("reviewFilter") ?: 0
        val snapshot = if (name == session.user) session.profileSnapshot() else null
        v<TextView>(R.id.nickname).text = snapshot?.nickname?.ifBlank { name } ?: name
        v<AdaptivePair>(R.id.profileNameRow).flexibleFirstMin = (v<TextView>(R.id.nickname).textSize * 3).toInt()
        if (snapshot != null) avatar(v(R.id.avatar), name, snapshot.hasAvatar)
        // 背景与主页资料并行，不等商品、动态和评价下载完成。
        if (snapshot?.hasCover != false) {
            ProfileCovers.show(this, name, v(R.id.cover))
        }
        if (name.isNotBlank() && name == session.user) {
            v<Button>(R.id.editProfile).apply {
                visibility = View.VISIBLE
                setOnClickListener {
                    startActivityForResult(Intent(this@UserProfile, EditProfile::class.java), 23)
                }
            }
            v<ImageView>(R.id.cover).apply {
                contentDescription = "调整或更换个人主页背景"
                setOnClickListener { if (!changingCover) chooseCover() }
            }
        }
        v<View>(R.id.back).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                finish()
            }
        })
        v<View>(R.id.stickyBack).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                finish()
            }
        })
        v<View>(R.id.fansCount).setOnClickListener { openConnections(true) }
        v<View>(R.id.followingCount).setOnClickListener { openConnections(false) }
        v<View>(R.id.creditBar).setOnClickListener { selectTab(1) }
        setupSticky()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("profileTab", tab)
        outState.putInt("reviewFilter", filter)
        super.onSaveInstanceState(outState)
    }

    private fun openConnections(followers: Boolean) {
        startActivity(Intent(this, ConnectionsPage::class.java)
            .putExtra("name", name).putExtra("followers", followers))
    }

    override fun onResume() {
        super.onResume()
        if (session.token.isNotEmpty() && !changingCover) load()
    }

    override fun onSignal() {
        if (tab == 2) load()
    }

    @Suppress("DEPRECATION")
    private fun setupCoverInsets() {
        val scroll = v<View>(R.id.scroll)
        val toolbar = v<View>(R.id.profileToolbar)
        val sticky = v<View>(R.id.stickyBar)
        val root = scroll.parent as View
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        WindowCompat.getInsetsController(window, root)?.isAppearanceLightStatusBars = false
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            root.setPadding(bars.left, 0, bars.right, bars.bottom)
            toolbar.setPaddingRelative(dp(4), bars.top + dp(4), dp(8), dp(8))
            sticky.setPadding(0, bars.top, 0, 0)
            insets
        }
        // 让昵称始终落在渐变的深色段，顶部按钮给状态栏和刘海留出空间。
        v<View>(R.id.cover).addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val height = maxOf(dp(98), ((bottom - top) * .58f).toInt())
            if (toolbar.minimumHeight != height) toolbar.minimumHeight = height
        }
    }

    private fun pinOffset() = (v<View>(R.id.tabBar).top - v<View>(R.id.stickyTabs).top).coerceAtLeast(0)

    private fun setupSticky() {
        val scroll = v<ScrollView>(R.id.scroll)
        val sticky = v<View>(R.id.stickyBar)
        fun update() {
            val pinned = scroll.scrollY > 0 && scroll.scrollY >= pinOffset()
            if (pinned == (sticky.visibility == View.VISIBLE)) return
            WindowCompat.getInsetsController(window, scroll)?.isAppearanceLightStatusBars =
                pinned && resources.getBoolean(R.bool.light_bars)
            if (pinned) {
                info?.let { avatar(v(R.id.stickyAvatar), it.name, it.hasAvatar) }
            }
            sticky.visibility = if (pinned) View.VISIBLE else View.INVISIBLE
        }
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> update() }
        v<View>(R.id.tabBar).addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> update() }
    }

    private fun load() {
        if (loading) return
        loading = true
        val previous = info
        if (previous == null) initialStatus("正在加载个人主页…")
        submit(object : Job<UserInfo>() {
            override fun run(): UserInfo = Api.user(session.token, name, visit = previous == null)

            override fun done(value: UserInfo) {
                loading = false
                info = value
                renderHeader(value)
                if (previous != null && previous.events == value.events && previous.reviews == value.reviews &&
                    previous.items == value.items && previous.reviewList == value.reviewList) return
                items.clear()
                items.addAll(value.items.filter(Good::visibleOnProfile).sortedBy { it.soldOut() })
                applyFilter()
                buildTabs()
                renderTab()
                if (previous == null) reveal(v(R.id.list))
            }

            override fun failed(message: String) {
                loading = false
                if (previous != null) return
                initialStatus("加载失败，点击重试", ::load)
            }
        })
    }

    private fun initialStatus(message: String, retry: (() -> Unit)? = null) {
        val box = v<LinearLayout>(R.id.list)
        box.removeAllViews()
        val label = empty(message)
        label.gravity = Gravity.CENTER
        notice(label, message, retry)
        box.addView(label)
    }

    private fun renderHeader(value: UserInfo) {
        val display = value.nickname?.takeIf { it.isNotBlank() } ?: value.name
        v<TextView>(R.id.stickyTitle).text = display
        v<TextView>(R.id.nickname).text = display
        v<TextView>(R.id.fansCount).text = "${value.followers} 粉丝"
        v<TextView>(R.id.followingCount).text = "${value.following} 关注"
        v<TextView>(R.id.seen).text = seenText(value.lastSeen)
        val area = value.tags.firstOrNull { it.startsWith("IP ") }?.removePrefix("IP ")
        showTag(R.id.campusTag, area)
        showTag(R.id.categoryTag, value.tags.firstOrNull { it.startsWith("常卖 ") })
        showTag(R.id.salesTag, if (value.sold > 0) "已售 ${value.sold} 件" else null)
        val credit = "卖家信用 · ${value.credit}"
        val rate = if (value.reviews > 0) "好评率 ${value.goodRate}%" else "暂无评价"
        v<TextView>(R.id.credit).apply {
            val width = resources.configuration.screenWidthDp
            val stacked = paint.measureText("$credit    $rate") > dp(width - 110)
            text = if (stacked) "$credit\n$rate" else "$credit    $rate"
        }
        v<View>(R.id.creditBar).visibility = View.VISIBLE
        avatar(v(R.id.avatar), value.name, value.hasAvatar)
        if (v<View>(R.id.stickyBar).isShown) avatar(v(R.id.stickyAvatar), value.name, value.hasAvatar)
        val background = v<ImageView>(R.id.cover)
        if (value.hasCover && background.drawable == null && !changingCover) {
            ProfileCovers.show(this, value.name, background)
        }
        if (value.name != session.user) {
            v<Button>(R.id.follow).apply {
                visibility = View.VISIBLE
                text = if (value.followed) "已关注" else "＋ 关注"
                isSelected = value.followed
                setTextColor(getColor(if (value.followed) android.R.color.white else R.color.profile_dusk))
                setOnClickListener(FollowClick())
                MarketMotion.press(this)
            }
        }
    }

    private fun coverProgress(label: String? = null) {
        changingCover = label != null
        v<View>(R.id.editProfile).visibility = if (changingCover) View.INVISIBLE else View.VISIBLE
        v<TextView>(R.id.coverStatus).apply {
            text = label
            visibility = if (changingCover) View.VISIBLE else View.GONE
        }
    }

    @Deprecated("Activity result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 23 && resultCode == Activity.RESULT_OK && data?.getBooleanExtra("coverChanged", false) == true) {
            ProfileCovers.show(this, name, v(R.id.cover))
            return
        }
    }

    override fun coverReading(busy: Boolean) = coverProgress(if (busy) "正在读取…" else null)

    override fun applyCover(bitmap: Bitmap) {
        val token = session.token
        if (session.user != name) return
        coverProgress("正在上传…")
        submit(object : Job<UserInfo>() {
            override fun run(): UserInfo {
                return Api.updateProfile(token, mapOf("cover" to encodeProfilePhoto(bitmap, 900_000)))
            }

            override fun done(value: UserInfo) {
                if (session.token != token || value.name != name) return
                coverProgress()
                session.rememberProfile(value, token)
                ProfileCovers.uploaded(this@UserProfile, bitmap)
                v<ImageView>(R.id.cover).apply {
                    tag = null
                    setImageBitmap(bitmap)
                }
                toast("主页背景已更新")
            }

            override fun failed(message: String) {
                coverProgress()
                toast(message)
            }
        })
    }

    private fun showTag(id: Int, label: String?) {
        v<TextView>(id).apply {
            text = label
            visibility = if (label.isNullOrBlank()) View.GONE else View.VISIBLE
        }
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

    private fun buildTabs() {
        buildTabRow(R.id.tabBar)
        buildTabRow(R.id.stickyTabs)
    }

    private fun buildTabRow(container: Int) {
        val row = v<LinearLayout>(container)
        row.removeAllViews()
        val value = info
        val labels = arrayOf("宝贝", "评价", "动态")
        val counts = intArrayOf(items.size, value?.reviews ?: 0, value?.events?.size ?: 0)
        for (i in labels.indices) {
            val active = tab == i
            val text = TextView(this).apply {
                text = SpannableString("${labels[i]} ${counts[i]}").apply {
                    setSpan(RelativeSizeSpan(.8f), labels[i].length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                textSize = 16f
                minimumHeight = dp(50)
                setPadding(0, dp(6), 0, dp(6))
                gravity = Gravity.CENTER
                isSelected = active
                setTextColor(getColor(if (active) R.color.accent else R.color.sub))
                setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
                if (active) setBackgroundResource(R.drawable.profile_tab_line)
                setOnClickListener { selectTab(i) }
                MarketMotion.press(this)
            }
            row.addView(text, LinearLayout.LayoutParams(0, -1, 1f))
        }
    }

    private fun selectTab(index: Int) {
        if (info == null || tab == index) return
        val pinned = v<View>(R.id.stickyBar).isShown
        tab = index
        buildTabs()
        renderTab()
        reveal(v(R.id.list))
        if (tab == 2) load()
        if (pinned) {
            val scroll = v<ScrollView>(R.id.scroll)
            scroll.post { scroll.scrollTo(0, pinOffset()) }
        }
    }

    private fun renderTab() {
        v<View>(R.id.reviewFilter).visibility =
            if (tab == 1 && !info?.reviewList.isNullOrEmpty()) View.VISIBLE else View.GONE
        val box = v<LinearLayout>(R.id.list)
        val timeline = tab == 2 && !info?.events.isNullOrEmpty()
        box.setBackgroundColor(getColor(if (timeline) R.color.surface else R.color.bg))
        box.removeAllViews()
        when (tab) {
            0 -> buildGoodsGrid(box)
            1 -> {
                buildFilter()
                buildReviews(box)
            }
            else -> buildEvents(box)
        }
    }

    private fun showEmpty(box: LinearLayout, title: String, canPublish: Boolean = false) {
        val panel = layoutInflater.inflate(R.layout.profile_empty, box, false)
        panel.findViewById<TextView>(R.id.emptyTitle).text = title
        panel.findViewById<View>(R.id.emptyArt).visibility = if (canPublish) View.VISIBLE else View.GONE
        if (canPublish) {
            panel.findViewById<Button>(R.id.emptyPublish).apply {
                visibility = View.VISIBLE
                setOnClickListener { startActivity(Intent(this@UserProfile, Publish::class.java)) }
                MarketMotion.press(this)
            }
        }
        box.addView(panel)
    }

    private fun buildGoodsGrid(box: LinearLayout) {
        if (items.isEmpty()) {
            val self = name == session.user
            showEmpty(box, if (self) "还没有发布宝贝" else "TA 还没有发布宝贝", self)
            return
        }
        box.addView(RecyclerView(this).apply {
            layoutManager = StaggeredGridLayoutManager(feedColumns(), StaggeredGridLayoutManager.VERTICAL)
            isNestedScrollingEnabled = false
            setPadding(dp(6), 0, dp(6), 0)
            adapter = GoodsAdapter(this@UserProfile, items, null, showSeller = false)
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun buildReviews(box: LinearLayout) {
        if (filteredReviews.isEmpty()) {
            showEmpty(box, if (info?.reviewList.isNullOrEmpty()) "双方互评后，评价会显示在这里" else "暂无符合条件的评价")
            return
        }
        for (review in filteredReviews) {
            val card = reviewRow(box, review)
            card.setBackgroundResource(R.drawable.card_bg)
            card.setPadding(dp(16), dp(16), dp(16), dp(16))
            (card.layoutParams as LinearLayout.LayoutParams).setMargins(dp(12), dp(6), dp(12), dp(6))
            box.addView(card)
        }
    }

    private fun reviewRow(box: LinearLayout, review: Review): View {
        val row = layoutInflater.inflate(R.layout.row_review, box, false)
        val rating = row.findViewById<TextView>(R.id.reviewRating)
        rating.text = review.rating
        rating.setTextColor(if (review.rating == "好评") getColor(R.color.success) else getColor(R.color.sub))
        row.findViewById<TextView>(R.id.reviewAuthor).text = review.shownName ?: review.authorName ?: review.author
        row.findViewById<TextView>(R.id.reviewTime).text = chatTime(review.at)
        row.findViewById<TextView>(R.id.reviewBody).text = review.body.ifEmpty { "（未填写评价内容）" }
        return row
    }

    private fun buildEvents(box: LinearLayout) {
        val value = info ?: return
        val activity = value.events.filter { it.type == "上新" || it.type == "卖出" }
        if (activity.isEmpty()) {
            showEmpty(box, "上新和卖出记录会显示在这里")
            return
        }
        val goods = value.items.associateBy { it.id }
        val zone = ZoneId.systemDefault()
        val dates = activity.sortedByDescending { it.at }.groupBy { event ->
            event.at.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
        }
        for ((date, events) in dates) {
            val section = layoutInflater.inflate(R.layout.section_activity, box, false)
            val content = section.findViewById<LinearLayout>(R.id.activityContent)
            val day = section.findViewById<TextView>(R.id.activityDay)
            day.text = date?.dayOfMonth?.toString() ?: "日期未记录"
            section.findViewById<TextView>(R.id.activityMonth).text = when {
                date == null -> ""
                date.year == LocalDate.now(zone).year -> "${date.monthValue}月"
                else -> "${date.year}年 ${date.monthValue}月"
            }
            for ((type, group) in events.groupBy { it.type }) {
                val label = empty(type + "了 ${group.size} 件闲置")
                label.setPadding(0, dp(12), 0, dp(8))
                content.addView(label)
                for (event in group) {
                    val good = goods[event.goods]
                    if (good != null) {
                        val row = layoutInflater.inflate(R.layout.row_activity_good, content, false)
                        row.findViewById<TextView>(R.id.title).text = good.title
                        row.findViewById<TextView>(R.id.price).text = "¥" + money(good.price)
                        picture(row.findViewById(R.id.photo), good.id, 0, false, good.revision)
                        row.setOnClickListener { open(Detail::class.java, good) }
                        content.addView(row)
                    } else {
                        content.addView(empty(event.text))
                    }
                    val review = event.review
                    if (type == "卖出" && review != null && review.goods == event.goods &&
                        review.target == value.name && review.author != value.name && review.role == "买家") {
                        val card = reviewRow(content, review)
                        val author = card.findViewById<TextView>(R.id.reviewAuthor)
                        author.text = "买家评价 · " + author.text
                        card.setBackgroundResource(R.drawable.activity_panel)
                        val params = card.layoutParams as LinearLayout.LayoutParams
                        params.bottomMargin = dp(12)
                        content.addView(card, params)
                    }
                }
            }
            box.addView(section)
        }
    }

    private fun empty(text: String): TextView {
        val view = TextView(this)
        view.text = text
        view.setTextColor(getColor(R.color.sub))
        view.textSize = 13f
        view.setPadding(dp(16), dp(14), dp(16), dp(14))
        return view
    }


    private fun buildFilter() {
        val row = v<LinearLayout>(R.id.filterChips)
        row.removeAllViews()
        val names = arrayOf("全部", "好评", "来自买家", "来自卖家")
        for (i in names.indices) {
            val text = TextView(this)
            text.text = names[i]
            text.textSize = 14f
            text.minimumHeight = dp(44)
            text.gravity = Gravity.CENTER
            text.setPadding(dp(14), dp(8), dp(14), dp(8))
            text.background = getDrawable(R.drawable.chip_bg)
            text.isSelected = filter == i
            text.setTextColor(if (filter == i) android.graphics.Color.WHITE else getColor(R.color.chip_text))
            text.setOnClickListener(FilterClick(i))
            MarketMotion.press(text)
            val params = LinearLayout.LayoutParams(-2, -2)
            params.setMargins(0, 0, dp(8), 0)
            row.addView(text, params)
        }
    }

    private inner class FilterClick(private val index: Int) : View.OnClickListener {
        override fun onClick(view: View?) {
            if (filter == index) return
            filter = index
            applyFilter()
            buildFilter()
            val box = v<LinearLayout>(R.id.list)
            box.removeAllViews()
            buildReviews(box)
        }
    }

    private fun applyFilter() {
        val value = info ?: return
        filteredReviews.clear()
        for (r in value.reviewList) {
            when (filter) {
                1 -> if (r.rating != "好评") continue
                2 -> if (r.role != "买家") continue
                3 -> if (r.role != "卖家") continue
            }
            filteredReviews.add(r)
        }
    }

    private inner class FollowClick : View.OnClickListener {
        override fun onClick(view: View?) {
            val value = info ?: return
            val button = v<Button>(R.id.follow)
            button.isEnabled = false
            submit(object : Job<FollowState>() {
                override fun run(): FollowState = Api.follow(session.token, value.name)

                override fun done(state: FollowState) {
                    button.isEnabled = true
                    toast(if (state.following) "已关注" else "已取消关注")
                    info = value.copy(followers = state.followers, followed = state.following)
                    renderHeader(info!!)
                }

                override fun failed(message: String) {
                    button.isEnabled = true
                    toast(message)
                }
            })
        }
    }
}

internal fun Activity.readProfilePhoto(uri: Uri, limit: Int): Bitmap {
    if (android.os.Build.VERSION.SDK_INT >= 28) {
        val source = android.graphics.ImageDecoder.createSource(contentResolver, uri)
        return android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val scale = minOf(1.0, limit.toDouble() / maxOf(info.size.width, info.size.height))
            decoder.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
            decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    options.inJustDecodeBounds = false
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > limit) options.inSampleSize *= 2
    return contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        ?: error("无法读取图片")
}

class EditProfile : CoverScreen() {
    private lateinit var nickname: EditText
    private var original = ""
    private var saving = false
    private var reading = false
    private val actions = intArrayOf(R.id.pick, R.id.avatarAction, R.id.cover, R.id.changeCover)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.edit_profile)
        v<View>(R.id.photoCard).clipToOutline = true
        v<View>(R.id.back).setOnClickListener { leave() }
        v<View>(R.id.save).setOnClickListener { save() }
        for (id in actions) {
            v<View>(id).setOnClickListener {
                if (id == R.id.pick || id == R.id.avatarAction) openAlbum(21) else chooseCover()
            }
        }
        val account = session.user
        v<TextView>(R.id.accountName).text = account
        v<View>(R.id.copyAccount).setOnClickListener {
            getSystemService(android.content.ClipboardManager::class.java)
                .setPrimaryClip(android.content.ClipData.newPlainText("校园集市账号", account))
            if (android.os.Build.VERSION.SDK_INT < 33) toast("账号已复制")
        }
        val snapshot = session.profileSnapshot()
        val portrait = v<ImageView>(R.id.avatar)
        if (draft.avatar == null) avatar(portrait, account, snapshot?.hasAvatar)
        else portrait.setImageBitmap(circle(draft.avatar!!))
        draft.cover?.let { v<ImageView>(R.id.cover).setImageBitmap(it) }
        if (snapshot?.hasCover != false && draft.cover == null) ProfileCovers.show(this, account, v(R.id.cover))
        nickname = v(R.id.nickname)
        original = snapshot?.nickname ?: account
        nickname.setText(original)
        nickname.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = render()
        })
        render()
        val token = session.token
        submit(object : Job<UserInfo>() {
            override fun run() = ProfileRequests.fetch(token)

            override fun done(value: UserInfo) {
                if (session.token != token || saving) return
                if (draft.avatar == null && snapshot?.hasAvatar != value.hasAvatar) {
                    avatar(portrait, account, value.hasAvatar)
                }
                val untouched = nickname.text.toString() == original
                original = value.nickname ?: value.name
                if (untouched && nickname.text.toString() != original) nickname.setText(original)
                if (value.hasCover && snapshot?.hasCover != true && draft.cover == null) {
                    ProfileCovers.show(this@EditProfile, account, v(R.id.cover))
                }
                render()
            }
        })
    }

    override fun coverReading(busy: Boolean) {
        reading = busy
        render()
    }

    override fun applyCover(bitmap: Bitmap) {
        v<ImageView>(R.id.cover).apply {
            tag = null
            setImageBitmap(bitmap)
        }
        render()
    }

    private fun changed() = nickname.text.toString().trim() != original || draft.avatar != null || draft.cover != null

    private fun render() {
        val length = nickname.text.toString().trim().length
        val invalid = length !in 2..16 && nickname.text.toString().trim() != original
        v<TextView>(R.id.nameCount).text = "${nickname.length()}/16"
        v<TextView>(R.id.tip).apply {
            text = when {
                invalid -> "昵称至少需要 2 个字符。"
                reading -> "正在处理图片…"
                else -> "昵称需为 2–16 个字符，不能与他人重复。"
            }
            setTextColor(getColor(if (invalid) R.color.price else R.color.sub))
        }
        for (id in actions) v<View>(id).isEnabled = !saving && !reading
        nickname.isEnabled = !saving
        v<TextView>(R.id.save).apply {
            isEnabled = !invalid && changed() && !saving && !reading
            text = if (saving) "保存中…" else "保存"
            setTextColor(getColor(if (isEnabled || saving) R.color.accent else R.color.sub))
        }
    }

    @Deprecated("Activity result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 21 || resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        reading = true
        render()
        submit(object : Job<Bitmap>() {
            override fun run(): Bitmap {
                val source = readProfilePhoto(uri, 720)
                val side = minOf(source.width, source.height)
                return Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2, side, side)
            }

            override fun done(value: Bitmap) {
                reading = false
                v<ImageView>(R.id.avatar).apply {
                    tag = null
                    setImageBitmap(circle(value))
                }
                draft.avatar = value
                render()
            }

            override fun failed(message: String) {
                reading = false
                render()
                toast("无法读取图片，请重新选择")
            }
        })
    }

    @Deprecated("Activity back")
    override fun onBackPressed() = leave()

    private fun leave() {
        if (saving) return
        if (!changed() && !reading) return finish()
        AlertDialog.Builder(this).setTitle("放弃未保存的修改？")
            .setNegativeButton("继续编辑", null)
            .setPositiveButton("放弃修改") { _, _ -> finish() }.show()
    }

    private fun save() {
        if (!v<View>(R.id.save).isEnabled) return
        val name = nickname.text.toString().trim()
        val token = session.token
        saving = true
        render()
        submit(object : Job<UserInfo>() {
            override fun run(): UserInfo {
                val body = HashMap<String, Any>()
                if (name != original) body["nickname"] = name
                draft.avatar?.let { body["avatar"] = encodeProfilePhoto(it, 500_000) }
                draft.cover?.let { body["cover"] = encodeProfilePhoto(it, 900_000) }
                return Api.updateProfile(token, body)
            }

            override fun done(value: UserInfo) {
                if (session.token != token) return finish()
                session.rememberProfile(value, token)
                draft.avatar?.let { updateAvatar(value.name, it) }
                draft.cover?.let { ProfileCovers.uploaded(this@EditProfile, it) }
                setResult(Activity.RESULT_OK, Intent().putExtra("coverChanged", draft.cover != null))
                toast("资料已更新")
                finish()
            }

            override fun failed(message: String) {
                saving = false
                render()
                toast(message)
            }
        })
    }
}

private fun encodeProfilePhoto(bitmap: Bitmap, limit: Int): String {
    val out = ByteArrayOutputStream()
    for (quality in 90 downTo 50 step 10) {
        out.reset()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) { "图片压缩失败" }
        if (out.size() <= limit) return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
    error("图片过大，请换一张")
}
