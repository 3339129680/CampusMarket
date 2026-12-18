package edu.campus.market

import android.app.Activity
import android.app.AlertDialog
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.content.IntentFilter
import android.util.Base64
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import java.util.Date

/** 后台任务：子线程执行，Handler 回到主线程，回调全部是匿名内部类。 */
abstract class Job<T> {
    abstract fun run(): T
    open fun done(value: T) {}
    open fun failed(message: String) {}
}

open class Screen : Activity() {
    val session: Session by lazy { Session(this) }
    val cache: Cache by lazy { Cache.of(this) }
    private val ui = Handler(Looper.getMainLooper())
    private var bar: BottomBar? = null
    private var fromTab = -1
    private var firstEntry = false
    // 同一账号跨页面复用已加载的商品图，商品修订号变化时重新加载。
    private companion object {
        private val avatars = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }
        private val photos = object : LruCache<String, Bitmap>(minOf(Runtime.getRuntime().maxMemory() / 8, 24L * 1024 * 1024).toInt()) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        firstEntry = state == null
        if (firstEntry) fromTab = intent.getIntExtra(BottomBar.FROM_TAB, -1)
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, R.anim.page_still, R.anim.page_still)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, R.anim.page_still, exitAnimation())
        }
    }

    private fun exitAnimation() = if (this is Home || this is Inbox || this is Profile ||
        !MarketMotion.enabled) R.anim.page_still else R.anim.page_exit

    @Suppress("DEPRECATION")
    override fun finish() {
        super.finish()
        if (android.os.Build.VERSION.SDK_INT < 34) overridePendingTransition(R.anim.page_still, exitAnimation())
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        fromTab = intent?.getIntExtra(BottomBar.FROM_TAB, -1) ?: -1
    }

    private fun pageContent(): View {
        val root = v<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
        return if (bar == null) root else (root as LinearLayout).getChildAt(0)
    }

    override fun onPostCreate(state: Bundle?) {
        super.onPostCreate(state)
        if (!isFinishing && MarketMotion.enabled) MarketMotion.bindControls(pageContent())
    }

    override fun onPostResume() {
        super.onPostResume()
        // 只消费一次点击来源，后台轮询和从相册返回都不重播。
        val source = fromTab
        fromTab = -1
        val initial = firstEntry
        firstEntry = false
        if (isFinishing || !MarketMotion.enabled || (!initial && source < 0)) return
        if (initial || bar?.isCurrent(source) != true) MarketMotion.enter(pageContent(), bar != null)
        if (source >= 0) {
            bar?.animateSelection(source)
            if (this is Publish) {
                val close = v<View>(R.id.back)
                close.rotation = -45f
                close.animate().rotation(0f).setDuration(240).setInterpolator(MarketMotion.ease).start()
            }
        }
    }

    fun reveal(view: View) {
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
            view.alpha = 1f
            return
        }
        view.alpha = 0f
        view.animate().alpha(1f).setDuration(140L).start()
    }

    fun notice(view: TextView, message: String?, retry: (() -> Unit)? = null) {
        view.text = message.orEmpty()
        view.visibility = if (message == null) View.GONE else View.VISIBLE
        view.setOnClickListener(if (retry == null) null else View.OnClickListener { retry() })
        view.isClickable = retry != null
    }

    fun <T : View> v(id: Int): T = findViewById(id)

    fun runOnUi(work: Runnable) {
        ui.post(work)
    }

    fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    open fun isCityMode(): Boolean = false

    fun open(type: Class<*>, good: Good?) {
        val intent = Intent(this, type)
        if (good != null) intent.putExtra("good", good)
        startActivity(intent)
    }

    @Suppress("DEPRECATION")
    fun item(): Good = intent.getSerializableExtra("good") as Good

    fun <T> submit(job: Job<T>) {
        val worker = object : Runnable {
            override fun run() {
                try {
                    val value = job.run()
                    ui.post(object : Runnable {
                        override fun run() {
                            if (!isFinishing && !isDestroyed) job.done(value)
                        }
                    })
                } catch (e: Exception) {
                    val message = requestError(e)
                    ui.post(object : Runnable {
                        override fun run() {
                            if (isFinishing || isDestroyed) return
                            if (e is ExpiredSession && this@Screen !is Login) {
                                session.clear()
                                toast("会话已失效，请重新登录")
                                startActivity(Intent(this@Screen, Login::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                            } else {
                                job.failed(message)
                            }
                        }
                    })
                }
            }
        }
        Thread(worker).start()
    }

    override fun setContentView(layout: Int) {
        if (this is Home || this is Inbox || this is Profile) {
            val shell = LinearLayout(this)
            shell.orientation = LinearLayout.VERTICAL
            shell.setBackgroundColor(getColor(R.color.bg))
            shell.addView(layoutInflater.inflate(layout, shell, false), LinearLayout.LayoutParams(-1, 0, 1f))
            val bottom = BottomBar(this)
            shell.addView(bottom, LinearLayout.LayoutParams(-1, -2))
            bar = bottom
            super.setContentView(shell)
        } else {
            super.setContentView(layout)
        }
    }

    private val priceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            bar?.bind()
            onSignal()
        }
    }

    /** 收到轮询广播后，子类可以刷新自己的列表。 */
    open fun onSignal() {}

    fun feedColumns(): Int {
        val config = resources.configuration
        return (config.screenWidthDp / (156 * config.fontScale.coerceAtLeast(1f))).toInt().coerceIn(1, 4)
    }

    fun refreshBar() {
        bar?.bind()
    }

    override fun onResume() {
        super.onResume()
        AppUpdates.resume(this)
        if (this is Login) return
        if (session.token.isEmpty()) {
            finish()
            return
        }
        registerReceiver(priceReceiver, IntentFilter(PriceService.signal))
        bar?.bind()
        startService(Intent(this, PriceService::class.java))
    }

    override fun onPause() {
        AppUpdates.pause(this)
        if (this !is Login) {
            try {
                unregisterReceiver(priceReceiver)
            } catch (e: Exception) {
                // 未注册时忽略
            }
            stopService(Intent(this, PriceService::class.java))
        }
        super.onPause()
    }

    protected fun updateAvatar(name: String, bitmap: Bitmap) {
        val round = circle(bitmap)
        avatars.put("a:$name", if (round.width > 256) Bitmap.createScaledBitmap(round, 256, 256, true) else round)
        if (name == session.user) {
            val small = Bitmap.createScaledBitmap(round, 128, 128, true)
            val buffer = java.io.ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, 85, buffer)
            val preview = Base64.encodeToString(buffer.toByteArray(), Base64.NO_WRAP)
            session.prefs.edit().putString("avatar_preview", preview).apply()
        }
    }

    private fun avatarPreview(name: String): Bitmap? {
        if (name != session.user) return null
        val saved = session.prefs.getString("avatar_preview", null) ?: return null
        return runCatching {
            val bytes = Base64.decode(saved, Base64.NO_WRAP)
            circle(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        }.getOrNull()
    }

    /** 未上传头像的账号共用本地插画，不把占位图写进用户头像缓存。 */
    fun avatar(view: ImageView, name: String, hasAvatar: Boolean? = null) {
        if (hasAvatar == false || name.isBlank()) {
            view.tag = null
            view.setImageResource(R.drawable.avatar)
            return
        }
        val key = "a:" + name
        val alreadyRequested = view.tag == key
        view.tag = key
        val cached = avatars.get(key)
        if (cached != null) {
            view.setImageBitmap(cached)
            return
        }
        if (alreadyRequested) return
        val preview = avatarPreview(name)
        if (preview != null) view.setImageBitmap(preview) else view.setImageResource(R.drawable.avatar)
        val token = session.token
        submit(object : Job<Bitmap?>() {
            override fun run(): Bitmap? {
                val bytes = Api.raw("/users/" + java.net.URLEncoder.encode(name, "UTF-8") + "/avatar", token)
                return if (bytes == null) null else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }

            override fun done(value: Bitmap?) {
                val stillBound = view.tag == key
                if (stillBound) view.tag = null
                if (value == null || token != session.token) return
                if (avatars.get(key) == null) updateAvatar(name, value)
                if (stillBound) view.setImageBitmap(avatars.get(key) ?: circle(value))
            }

            override fun failed(message: String) {
                if (view.tag == key) view.tag = null
            }
        })
    }

    protected fun circle(source: Bitmap): Bitmap {
        val size = Math.min(source.width, source.height)
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(output)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.shader = android.graphics.BitmapShader(source, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        return output
    }

    /** 首页卡片用：24 小时内、48 小时内、更早。 */
    fun publishTime(created: Long): String {
        if (created <= 0) return ""
        val hours = (System.currentTimeMillis() - created) / 3600000L
        return when {
            hours < 24 -> "24小时内发布"
            hours < 48 -> "48小时内发布"
            hours < 24 * 30 -> (hours / 24).toString() + "天前发布"
            else -> "1个月前发布"
        }
    }

    fun listTime(at: Long): String {
        if (at <= 0) return ""
        val now = java.util.Calendar.getInstance()
        val then = java.util.Calendar.getInstance()
        then.timeInMillis = at
        val sameDay = now.get(java.util.Calendar.YEAR) == then.get(java.util.Calendar.YEAR) &&
            now.get(java.util.Calendar.DAY_OF_YEAR) == then.get(java.util.Calendar.DAY_OF_YEAR)
        if (sameDay) return java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA).format(java.util.Date(at))
        val yesterday = java.util.Calendar.getInstance()
        yesterday.add(java.util.Calendar.DATE, -1)
        val isYesterday = yesterday.get(java.util.Calendar.YEAR) == then.get(java.util.Calendar.YEAR) &&
            yesterday.get(java.util.Calendar.DAY_OF_YEAR) == then.get(java.util.Calendar.DAY_OF_YEAR)
        if (isYesterday) return "昨天"
        return java.text.SimpleDateFormat("MM-dd", java.util.Locale.CHINA).format(java.util.Date(at))
    }

    fun chatTime(at: Long): String = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(at))

    fun picture(view: ImageView, id: Int, pos: Int, large: Boolean, revision: Int, fadeIn: Boolean = false, thumbnail: Boolean = false) {
        val baseKey = "${session.user}:$id:$pos:$revision"
        val key = "$baseKey:$large:$thumbnail"
        val tag = Any()
        view.tag = tag
        view.animate().cancel()
        view.alpha = 1f
        val cached = photos.get(key)
        if (cached != null) {
            view.setImageBitmap(cached)
            return
        }
        // 详情页先显示同一版本的封面，等高清图返回再替换。
        val preview = if (thumbnail) null else photos.get("$baseKey:false:true")
        view.setImageBitmap(preview)
        val token = session.token
        val targetWidth = if (large) resources.displayMetrics.widthPixels else view.width
        val targetHeight = if (large) resources.displayMetrics.heightPixels else view.height
        submit(object : Job<Bitmap?>() {
            override fun run(): Bitmap? {
                val path = "/goods/$id/image/$pos" + if (thumbnail) "?thumb=1" else ""
                val response = Api.client.newCall(Api.request(path, token, null)).execute()
                try {
                    if (!response.isSuccessful) return null
                    val bytes = response.body()?.bytes()
                    return decode(bytes, targetWidth, targetHeight)
                } finally {
                    response.close()
                }
            }

            override fun done(value: Bitmap?) {
                if (value == null) return
                photos.put(key, value)
                if (view.tag === tag) {
                    view.setImageBitmap(value)
                    if (fadeIn && preview == null) reveal(view)
                }
            }
        })
    }

    private fun decode(bytes: ByteArray?, width: Int, height: Int): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options()
        bounds.inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val fallback = resources.displayMetrics.widthPixels / 2
        val maxWidth = if (width > 0) width else fallback
        val maxHeight = if (height > 0) height else fallback
        var sample = 1
        while (bounds.outWidth / sample > maxWidth * 2 || bounds.outHeight / sample > maxHeight * 2) sample *= 2
        val options = BitmapFactory.Options()
        options.inSampleSize = sample
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (e: Exception) {
            null
        }
    }

    /** 判断当前用户是否是商品卖家，详情页与消息页共用。 */
    fun mine(good: Good): Boolean = good.owner == session.user
}

/** 前台轮询：刷新未读数并检查收藏降价，广播给界面。 */
class PriceService : Service() {
    companion object {
        const val signal = "edu.campus.market.PRICE"
    }

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var active = true
    private val poll: Runnable = object : Runnable {
        override fun run() {
            val session = Session(this@PriceService)
            val token = session.token
            if (token.isEmpty()) {
                if (active) handler.postDelayed(this, 15000)
                return
            }
            Thread(object : Runnable {
                override fun run() {
                    try {
                        refreshInbox(session)
                        if (active) sendBroadcast(Intent(signal).setPackage(packageName))
                        checkDrops(session)
                    } catch (e: Exception) {
                        if (e is ExpiredSession && active && session.token == token) {
                            session.clear()
                            sendBroadcast(Intent(signal).setPackage(packageName))
                        }
                    }
                    if (active) handler.postDelayed(poll, 15000)
                }
            }).start()
        }
    }

    private fun checkDrops(session: Session) {
        val cache = Cache.of(this)
        val current = cache.syncFavorites(session, emptyList(), emptyList())
        val byId = HashMap<Int, Good>()
        for (good in current) byId[good.id] = good
        for (old in cache.favorites(session.user)) {
            val good = byId[old.id]
            if (good == null) continue
            if (good.price < old.price && cache.update(session.user, good, old.price)) {
                val key = "drops:" + session.user
                val note = good.title + "　¥" + money(old.price) + " → ¥" + money(good.price)
                val previous = session.prefs.getString(key, null)
                val text = if (previous.isNullOrEmpty()) note else previous + "\n" + note
                session.prefs.edit().putString(key, text).commit()
                sendBroadcast(Intent(signal).setPackage(packageName))
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        handler.post(poll)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        active = false
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}

class Login : Screen() {
    private var register = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.login)
        if (session.token.isNotBlank()) {
            open(Home::class.java, null)
            finish()
            return
        }
        val remember = v<CheckBox>(R.id.remember)
        remember.isChecked = session.prefs.getBoolean("remember", false)
        if (remember.isChecked) {
            v<EditText>(R.id.name).setText(session.prefs.getString("last", ""))
            v<EditText>(R.id.password).setText(session.recalled())
        }
        v<Button>(R.id.login).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                enter()
            }
        })
        v<TextView>(R.id.register).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                register = !register
                v<EditText>(R.id.password).hint = if (register) "密码（至少 4 位）" else "密码"
                setSubmitting(false)
                v<TextView>(R.id.register).text = if (register) "已有账号？返回登录" else "没有账号？注册新账号"
                v<TextView>(R.id.loginError).visibility = View.GONE
            }
        })
    }

    private fun setSubmitting(busy: Boolean) {
        for (id in intArrayOf(R.id.name, R.id.password, R.id.remember, R.id.register, R.id.login)) {
            v<View>(id).isEnabled = !busy
        }
        v<Button>(R.id.login).text = when {
            busy && register -> "注册中…"
            busy -> "登录中…"
            register -> "注册并登录"
            else -> "登录"
        }
        v<View>(R.id.loginProgress).visibility =
            if (busy && MarketMotion.enabled) View.VISIBLE else View.GONE
    }

    private fun showError(message: String) {
        val error = v<TextView>(R.id.loginError)
        error.text = message
        error.visibility = View.VISIBLE
    }

    private fun enter() {
        v<TextView>(R.id.loginError).visibility = View.GONE
        val name = v<EditText>(R.id.name).text.toString().trim()
        val password = v<EditText>(R.id.password).text.toString()
        if (name.isEmpty() || password.isEmpty()) {
            showError("请输入用户名和密码")
            return
        }
        val route = if (register) "/register" else "/login"
        val body = HashMap<String, Any>()
        body["name"] = name
        body["password"] = password
        setSubmitting(true)
        submit(object : Job<Account>() {
            override fun run(): Account = gson.fromJson(Api.call(route, "", body), Account::class.java)

            override fun done(value: Account) {
                session.save(value, password, v<CheckBox>(R.id.remember).isChecked)
                open(Home::class.java, null)
                finish()
            }

            override fun failed(message: String) {
                setSubmitting(false)
                showError(message.replaceFirst("账号或密码错误", "用户名或密码错误"))
            }
        })
    }
}

class Home : Screen() {
    private val items = ArrayList<Good>()
    private var adapter: GoodsAdapter? = null
    private var offset = 0
    private var more = true
    private var loading = false
    private var sort = "new"
    private var city = false
    private var keyword = ""
    private data class Anchor(val index: Int, val top: Int)
    private data class Feed(val items: List<Good>, val offset: Int, val more: Boolean, val anchor: Anchor?)
    private val feeds = LruCache<String, Feed>(8)
    private var activeFeed: String? = null
    private var loaded = false
    private var requestVersion = 0
    private var refreshCall: Call? = null
    private var cityArea = "本校"

    override fun isCityMode(): Boolean = city

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.home)
        city = intent.getBooleanExtra("city", false)
        v<TextView>(R.id.city).text = if (city) cityArea else "全部"
        if (city) {
            v<TextView>(R.id.searchHint).text = "搜索本校闲置"
        }
        v<TextView>(R.id.city).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                chooseArea()
            }
        })
        v<LinearLayout>(R.id.searchbar).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                startActivity(Intent(this@Home, Search::class.java))
            }
        })
        val grid = v<RecyclerView>(R.id.grid)
        grid.layoutManager = GridLayoutManager(this, feedColumns())
        grid.itemAnimator = null
        adapter = GoodsAdapter(this, items, null)
        grid.adapter = adapter
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0 || items.isEmpty()) return
                val last = when (val manager = recyclerView.layoutManager) {
                    is StaggeredGridLayoutManager -> manager.findLastVisibleItemPositions(null).maxOrNull() ?: return
                    is GridLayoutManager -> manager.findLastVisibleItemPosition()
                    else -> return
                }
                if (last >= items.size - 4) loadMore()
            }
        })
        buildTabs()
        val token = session.token
        if (token.isNotEmpty() && session.profileSnapshot() == null) {
            submit(object : Job<UserInfo>() {
                override fun run() = ProfileRequests.fetch(token)
                override fun done(value: UserInfo) = session.rememberProfile(value, token)
            })
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent == null) return
        setIntent(intent)
        val wanted = intent.getBooleanExtra("city", false)
        if (wanted != city) {
            city = wanted
            v<TextView>(R.id.city).text = if (city) cityArea else "全部"
            v<TextView>(R.id.searchHint).text = if (city) "搜索本校闲置" else "搜索商品或用户"
            refreshFeed()
        }
        refreshBar()
    }

    override fun onResume() {
        super.onResume()
        if (session.token.isNotEmpty()) {
            if (items.any(Api::paidLocally)) replace(items.filterNot(Api::paidLocally), anchor())
            refreshFeed()
        }
    }

    private var lastRefresh = 0L

    override fun onSignal() {
        // 复用前台轮询，让停留在首页的其他账号也能同步付款后的变化。
        if (!loading && android.os.SystemClock.elapsedRealtime() - lastRefresh >= 15_000L) refreshFeed()
    }

    private fun buildTabs() {
        val row = v<LinearLayout>(R.id.tabs)
        row.removeAllViews()
        val labels = arrayOf("推荐", "最新", "低价", "想要多")
        val keys = arrayOf("", "new", "priceAsc", "wants")
        for (i in 0 until labels.size) {
            val text = TextView(this)
            text.text = labels[i]
            text.textSize = 14f
            text.gravity = android.view.Gravity.CENTER
            text.minHeight = dp(44)
            text.minWidth = dp(58)
            text.setPadding(dp(8), dp(4), dp(8), dp(4))
            val active = sort == keys[i]
            text.isSelected = active
            if (active) text.setBackgroundResource(R.drawable.segment)
            text.setTextColor(if (active) getColor(R.color.ink) else getColor(R.color.sub))
            text.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
            text.setOnClickListener(TabClick(keys[i]))
            MarketMotion.press(text)
            val params = LinearLayout.LayoutParams(-2, -2, 1f)
            row.addView(text, params)
        }
    }

    private inner class TabClick(private val key: String) : View.OnClickListener {
        override fun onClick(view: View?) {
            if (sort == key) return
            sort = key
            buildTabs()
            refreshFeed()
            if (loaded) reveal(v(R.id.grid))
        }
    }

    private fun chooseArea() {
        val options = ArrayList<String>()
        options.add("全部校区")
        for (area in areas) options.add(area)
        val array = Array<String>(options.size) { options[it] }
        AlertDialog.Builder(this).setTitle("选择校区").setItems(array, object : DialogInterface.OnClickListener {
            override fun onClick(dialog: DialogInterface?, which: Int) {
                v<TextView>(R.id.city).text = if (which == 0) "全部" else options[which]
                city = which != 0
                if (city) cityArea = options[which]
                refreshBar()
                refreshFeed()
            }
        }).show()
    }

    private fun feedKey(): String = buildString {
        if (sort.isNotEmpty()) append("&sort=").append(sort)
        if (city) append("&area=").append(android.net.Uri.encode(cityArea))
        if (keyword.isNotEmpty()) append("&q=").append(android.net.Uri.encode(keyword))
    }

    private fun query(key: String, offset: Int, limit: Int) =
        "/goods?offset=$offset&limit=$limit$key"

    private fun anchor(): Anchor? {
        val grid = v<RecyclerView>(R.id.grid)
        val manager = grid.layoutManager as? StaggeredGridLayoutManager ?: return null
        val index = manager.findFirstVisibleItemPositions(null).filter { it in items.indices }.minOrNull()
            ?: return null
        val view = manager.findViewByPosition(index) ?: return null
        val top = manager.getDecoratedTop(view) - grid.paddingTop
        return if (index == 0 && top >= 0) null else Anchor(index, top)
    }

    // 不足一行也保留正常列宽，首件固定在起始列，不继承瀑布流的分列记录。
    private fun layoutFeed(grid: RecyclerView, count: Int, reset: Boolean = false) {
        val columns = feedColumns()
        if (count <= columns) {
            if (grid.layoutManager !is GridLayoutManager) grid.layoutManager = GridLayoutManager(this, columns)
        } else if (reset || grid.layoutManager !is StaggeredGridLayoutManager) {
            grid.layoutManager = StaggeredGridLayoutManager(columns, StaggeredGridLayoutManager.VERTICAL)
        }
    }

    private fun replace(next: List<Good>, position: Anchor?, reset: Boolean = false) {
        val grid = v<RecyclerView>(R.id.grid)
        layoutFeed(grid, next.size, reset)
        val old = items.toList()
        if (old == next) return
        val near = position?.let { mark ->
            val indices = next.withIndex().associate { it.value.id to it.index }
            old.indices.sortedBy { kotlin.math.abs(it - mark.index) }
                .firstNotNullOfOrNull { indices[old[it].id] }
        }
        items.clear()
        items.addAll(next)
        adapter?.notifyDataSetChanged()
        if (position != null && next.isNotEmpty()) {
            (grid.layoutManager as? StaggeredGridLayoutManager)
                ?.scrollToPositionWithOffset(near ?: position.index.coerceIn(next.indices), position.top)
        }
    }

    private fun refreshFeed() {
        val token = session.token
        if (token.isEmpty()) {
            startActivity(Intent(this, Login::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            return
        }
        val key = feedKey()
        if (activeFeed == key && refreshCall != null) return
        lastRefresh = android.os.SystemClock.elapsedRealtime()
        if (activeFeed != key) {
            if (loaded) activeFeed?.let { feeds.put(it, Feed(items.toList(), offset, more, anchor())) }
            activeFeed = key
            val cached = feeds.get(key)
            loaded = cached != null
            offset = cached?.offset ?: 0
            more = cached?.more ?: true
            val grid = v<RecyclerView>(R.id.grid)
            grid.stopScroll()
            replace(cached?.items.orEmpty().filterNot(Api::paidLocally), null, reset = true)
            cached?.anchor?.takeIf { it.index in items.indices }?.let {
                (grid.layoutManager as? StaggeredGridLayoutManager)?.scrollToPositionWithOffset(it.index, it.top)
            }
        }
        val version = ++requestVersion
        refreshCall?.cancel()
        loading = true
        val amount = maxOf(20, items.size)
        val firstLimit = minOf(50, amount)
        val placeholder = v<View>(R.id.feedSkeleton)
        placeholder.visibility = if (loaded) View.GONE else View.VISIBLE
        notice(v(R.id.result), if (loaded && items.isEmpty()) emptyFeedText() else null)
        val call = Api.client.newCall(Api.request(query(key, 0, firstLimit), token, null))
        refreshCall = call
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                runOnUi { if (!isDestroyed && version == requestVersion) showError(requestError(e)) }
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    var page = response.use { Api.page(Api.decode(it.code(), it.body()?.string().orEmpty(), token.isNotEmpty())) }
                    val goods = ArrayList(page.items)
                    var consumed = page.items.size
                    while (!call.isCanceled() && page.more && consumed < amount && page.items.isNotEmpty()) {
                        page = Api.page(Api.call(query(key, consumed, minOf(50, amount - consumed)), token, null))
                        goods.addAll(page.items)
                        consumed += page.items.size
                    }
                    Triple(goods.distinctBy { it.id }, consumed, page.more)
                }
                runOnUi {
                    if (isDestroyed || version != requestVersion) return@runOnUi
                    result.fold({ (goods, consumed, hasMore) ->
                        val first = !loaded
                        val current = goods.filterNot(Api::paidLocally)
                        if (session.token == token && !city) RecentFeed.save(session.user, current)
                        replace(current, anchor())
                        loaded = true
                        more = hasMore
                        offset = consumed
                        loading = false
                        refreshCall = null
                        placeholder.visibility = View.GONE
                        notice(v(R.id.result), if (items.isEmpty()) emptyFeedText() else null)
                        if (first && items.isNotEmpty()) reveal(v(R.id.grid))
                    }, {
                        if (it is ExpiredSession) {
                            val currentToken = session.token
                            if (currentToken == token || currentToken.isEmpty()) {
                                session.clear()
                                startActivity(Intent(this@Home, Login::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                            }
                            return@runOnUi
                        }
                        showError(requestError(it))
                    })
                }
            }
        })
    }

    private fun emptyFeedText() = if (city) "这个校区暂无闲置" else "还没有商品"

    private fun showError(message: String) {
        loading = false
        refreshCall = null
        v<View>(R.id.feedSkeleton).visibility = View.GONE
        if (items.isNotEmpty()) {
            toast("刷新失败，继续显示已加载商品")
            return
        }
        val notice = v<TextView>(R.id.result)
        notice.visibility = View.VISIBLE
        notice.text = if (message.isBlank()) "加载失败，点击重试" else "加载失败，点击重试\n$message"
        notice.setOnClickListener { refreshFeed() }
    }

    private fun loadMore() {
        val key = activeFeed ?: return
        if (!more || loading) return
        loading = true
        val version = requestVersion
        val path = query(key, offset, 20)
        submit(object : Job<Page>() {
            override fun run(): Page = Api.page(Api.call(path, session.token, null))

            override fun done(value: Page) {
                if (version != requestVersion) return
                loading = false
                offset += value.items.size
                more = value.more
                val existing = items.mapTo(HashSet()) { it.id }
                val start = items.size
                items.addAll(value.items.filter { !Api.paidLocally(it) && existing.add(it.id) })
                layoutFeed(v(R.id.grid), items.size)
                adapter?.notifyItemRangeInserted(start, items.size - start)
            }

            override fun failed(message: String) {
                if (version == requestVersion) loading = false
            }
        })
    }

    override fun onDestroy() {
        refreshCall?.cancel()
        super.onDestroy()
    }
}

class Search : Screen() {
    private val items = ArrayList<Good>()
    private var adapter: GoodsAdapter? = null
    private var version = 0

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.search)
        v<View>(R.id.back).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                finish()
            }
        })
        v<TextView>(R.id.go).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                search()
            }
        })
        val keyword = v<EditText>(R.id.keyword)
        keyword.setOnEditorActionListener(object : TextView.OnEditorActionListener {
            override fun onEditorAction(view: TextView?, action: Int, event: android.view.KeyEvent?): Boolean {
                search()
                return true
            }
        })
        val grid = v<RecyclerView>(R.id.grid)
        grid.layoutManager = StaggeredGridLayoutManager(feedColumns(), StaggeredGridLayoutManager.VERTICAL)
        adapter = GoodsAdapter(this, items, null)
        grid.adapter = adapter
    }

    override fun onResume() {
        super.onResume()
        if (items.removeAll(Api::paidLocally)) {
            adapter?.notifyDataSetChanged()
            search()
        }
    }

    private fun search() {
        val keyword = v<EditText>(R.id.keyword).text.toString().trim()
        if (keyword.isEmpty()) {
            toast("请输入搜索关键词")
            return
        }
        val request = ++version
        v<TextView>(R.id.result).text = "搜索中…"
        v<TextView>(R.id.empty).visibility = View.GONE
        submit(object : Job<Page>() {
            override fun run(): Page = Api.page(Api.call("/goods?limit=40&q=" + android.net.Uri.encode(keyword), session.token, null))

            override fun done(value: Page) {
                if (request != version) return
                val first = items.isEmpty()
                items.clear()
                items.addAll(value.items.filterNot(Api::paidLocally))
                adapter?.notifyDataSetChanged()
                v<TextView>(R.id.result).text = "共 " + value.total + " 件相关宝贝"
                val empty = v<TextView>(R.id.empty)
                if (items.isEmpty()) {
                    empty.visibility = View.VISIBLE
                    notice(empty, "没有找到与「" + keyword + "」相关的宝贝")
                } else {
                    empty.visibility = View.GONE
                    if (first) reveal(v(R.id.grid))
                }
            }

            override fun failed(message: String) {
                if (request != version) return
                v<TextView>(R.id.result).text = "搜索失败"
                val empty = v<TextView>(R.id.empty)
                if (items.isEmpty()) notice(empty, "搜索失败，点击重试", ::search)
                else toast("搜索失败，继续显示上次结果")
            }
        })
    }
}

/** 仅在进程内短时复用本账号已加载的首页商品，推荐接口返回后替换。 */
private object RecentFeed {
    private var account = ""
    private var updated = 0L
    private var items: List<Good> = emptyList()

    fun save(user: String, goods: List<Good>) {
        account = user
        updated = android.os.SystemClock.elapsedRealtime()
        items = goods.take(6)
    }

    fun read(user: String): List<Good> =
        if (account == user && android.os.SystemClock.elapsedRealtime() - updated < 30_000L) items else emptyList()
}

class Profile : Screen() {
    private val recommend = ArrayList<Good>()
    private var recommendAdapter: GoodsAdapter? = null
    private var profileLoading = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.profile)
        v<TextView>(R.id.checkUpdate).apply {
            text = "检查更新    v" + BuildConfig.VERSION_NAME
            setOnClickListener { AppUpdates.checkManually(this@Profile) }
        }
        v<TextView>(R.id.edit).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                startActivity(Intent(this@Profile, EditProfile::class.java))
            }
        })
        v<View>(R.id.identity).setOnClickListener(MeClick())
        v<View>(R.id.mine).setOnClickListener(Entry(0))
        v<View>(R.id.statFav).setOnClickListener(Entry(1))
        v<View>(R.id.buy).setOnClickListener(Entry(2))
        v<View>(R.id.sell).setOnClickListener(Entry(3))
        v<Button>(R.id.logout).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                logout()
            }
        })
        val grid = v<RecyclerView>(R.id.recommend)
        grid.layoutManager = androidx.recyclerview.widget.StaggeredGridLayoutManager(feedColumns(), androidx.recyclerview.widget.StaggeredGridLayoutManager.VERTICAL)
        recommend.addAll(RecentFeed.read(session.user).filterNot(Api::paidLocally))
        recommendAdapter = GoodsAdapter(this, recommend, null)
        grid.adapter = recommendAdapter
        loadRecommend()
    }

    private inner class Entry(private val tab: Int) : View.OnClickListener {
        override fun onClick(view: View?) {
            val intent = when (tab) {
                0 -> Intent(this@Profile, PublishedPage::class.java)
                1 -> Intent(this@Profile, MyPosts::class.java)
                else -> Intent(this@Profile, OrdersPage::class.java).putExtra("selling", tab == 3)
            }
            startActivity(intent)
        }
    }

    private inner class MeClick : View.OnClickListener {
        override fun onClick(view: View?) {
            startActivity(Intent(this@Profile, UserProfile::class.java).putExtra("name", session.user))
        }
    }

    override fun onResume() {
        super.onResume()
        if (session.token.isEmpty()) return
        if (recommend.removeAll(Api::paidLocally)) recommendAdapter?.notifyDataSetChanged()
        val saved = session.profileSnapshot()
        if (saved != null) {
            displayProfile(saved)
            if (saved.hasCover) ProfileCovers.show(this, saved.name)
        } else {
            v<TextView>(R.id.name).text = session.user
            avatar(v(R.id.avatar), session.user)
        }
        load()
    }

    override fun onSignal() {
        if (session.token.isNotEmpty()) load()
    }

    private fun displayProfile(value: UserInfo) {
        v<TextView>(R.id.name).text = value.nickname?.takeIf { it.isNotBlank() } ?: value.name
        v<TextView>(R.id.credit).text = "信用" + value.credit
        notice(v(R.id.meta), "会员名：" + value.name + " · 来访 " + value.visits)
        v<TextView>(R.id.posts).text = value.listings.toString()
        avatar(v(R.id.avatar), value.name, value.hasAvatar)
        value.counts?.let(::showCounts)
    }

    private fun load() {
        val token = session.token
        if (profileLoading || token.isEmpty()) return
        profileLoading = true
        submit(object : Job<UserInfo>() {
            override fun run() = ProfileRequests.fetch(token)

            override fun done(value: UserInfo) {
                profileLoading = false
                if (session.token != token || session.user != value.name) return
                if (value.hasCover && session.profileSnapshot()?.hasCover != true) {
                    ProfileCovers.show(this@Profile, value.name)
                }
                session.rememberProfile(value, token)
                displayProfile(value)
                if (value.counts == null) loadLegacyCounts()
            }

            override fun failed(message: String) {
                profileLoading = false
                if (session.token != token) return
                if (session.profileSnapshot() != null) toast("刷新失败，已显示上次的资料")
                else notice(v(R.id.meta), "加载失败，点击重试", ::load)
            }
        })
    }

    private fun showCounts(counts: ProfileCounts) {
        v<TextView>(R.id.sold).text = counts.sold.toString()
        v<TextView>(R.id.bought).text = counts.bought.toString()
        v<TextView>(R.id.favCount).text = counts.favorites.toString()
    }

    private fun loadLegacyCounts() {
        submit(object : Job<ProfileCounts>() {
            override fun run() = ProfileCounts(
                bought = Api.orders(session.token, "buyer").size,
                sold = Api.orders(session.token, "seller").size,
                favorites = cache.syncFavorites(session, emptyList(), emptyList()).size
            )
            override fun done(value: ProfileCounts) = showCounts(value)
        })
    }

    private fun loadRecommend() {
        val token = session.token
        if (token.isEmpty()) return
        submit(object : Job<Page>() {
            override fun run(): Page = Api.page(Api.call("/goods?limit=6", token, null))

            override fun done(value: Page) {
                if (session.token != token || recommend == value.items) return
                recommend.clear()
                recommend.addAll(value.items.filterNot(Api::paidLocally))
                recommendAdapter?.notifyDataSetChanged()
            }
        })
    }

    private fun logout() {
        RecentFeed.save("", emptyList())
        val token = session.token
        session.clear()
        submit(object : Job<Boolean>() {
            override fun run(): Boolean {
                if (token.isNotEmpty()) Api.call("/logout", token, emptyMap())
                return true
            }
        })
        startActivity(Intent(this, Login::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }
}

class MyPosts : Screen() {
    private val goods = ArrayList<Good>()
    private lateinit var adapter: GoodsRowAdapter

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.myposts)
        v<View>(R.id.back).setOnClickListener { finish() }
        v<TextView>(R.id.title).text = "我的收藏"
        adapter = GoodsRowAdapter(this, goods)
        v<RecyclerView>(R.id.list).apply {
            layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this@MyPosts)
            adapter = this@MyPosts.adapter
        }
    }

    override fun onResume() {
        super.onResume()
        if (session.token.isEmpty()) return
        val value = cache.favorites(session.user)
        if (goods != value) {
            goods.clear()
            goods.addAll(value)
            adapter.notifyDataSetChanged()
        }
        notice(v(R.id.empty), if (goods.isEmpty()) "还没有收藏，去集市逛逛" else null)
    }
}
