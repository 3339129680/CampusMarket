package edu.campus.market

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import java.io.Serializable
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import java.util.concurrent.FutureTask
import java.util.concurrent.ConcurrentHashMap
import java.math.BigDecimal
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Good(
    val id: Int,
    val owner: String,
    val title: String,
    val category: String,
    val price: Int,
    val description: String,
    val status: String,
    val quality: String? = null,
    val photoCount: Int = 1,
    val revision: Int = 0,
    val hidden: Int = 0,
    val blocked: Int = 0,
    val ownerDisabled: Int = 0,
    val reason: String? = null,
    val ownerNickname: String? = null,
    val ownerCredit: String? = null,
    val ownerSeen: Long = 0,
    val shipping: Int = 0,
    val area: String = "本校",
    val created: Long = 0,
    val wants: Int = 0,
    val wanted: Boolean = false,
    val work: String? = null,
    val role: String? = null,
    val views: Int = 0,
    val sold: Int = 0,
    val offMarket: Int = 0,
    val favCount: Int = 0,
    val commentCount: Int = 0,
    val categoryId: String? = null,
    val attributesJson: String? = null
) : Serializable {
    fun displayState(): String = when {
        blocked != 0 -> "管理下架"
        ownerDisabled != 0 -> "账号停用"
        soldOut() -> "已售"
        offMarket != 0 -> "交易中"
        hidden != 0 -> "卖家下架"
        else -> status
    }

    fun available(): Boolean = displayState() == "在售"

    fun soldOut(): Boolean = sold != 0 || status == "已售"

    fun archived() = hidden != 0 || blocked != 0 || ownerDisabled != 0 || offMarket != 0 || soldOut()

    // 个人主页保留成交记录，交易中、主动下架和被屏蔽的商品仍不可见。
    fun visibleOnProfile() = hidden == 0 && blocked == 0 && ownerDisabled == 0 && (offMarket == 0 || soldOut())
}

data class ProfilePerson(val name: String, val nickname: String?)
data class ConnectionPage(val items: List<ProfilePerson>, val more: Boolean)

data class Comment(
    val id: Int,
    val author: String,
    val parent: Int = 0,
    val body: String = "",
    val at: Long = 0,
    val authorName: String? = null,
    val mine: Boolean = false,
    val canDelete: Boolean = false
)

data class FollowState(val following: Boolean = false, val followers: Int = 0, val followingCount: Int = 0)

data class Conversation(
    val goods: Int,
    val buyer: String,
    val title: String,
    val owner: String,
    val body: String,
    val unread: Int,
    val item: Good,
    val lastAt: Long = 0,
    val orderState: String? = null,
    val newReviews: Int = 0,
    val peerNickname: String? = null
)

data class Order(
    val id: Int,
    val goods: Int,
    val buyer: String,
    val seller: String,
    val price: Int,
    val state: String,
    val at: Long = 0,
    val paid: Long = 0,
    val shipped: Long = 0,
    val done: Long = 0,
    val title: String? = null,
    val reviewCount: Int = 0,
    val area: String? = null,
    val revision: Int = 0,
    val peerNickname: String? = null,
    val reviewedByMe: Int = 0,
    val orderReviews: List<Review>? = null
) : Serializable

data class Review(
    val id: Int,
    val goods: Int,
    val orderId: Int,
    val author: String,
    val target: String,
    val rating: String,
    val body: String,
    val at: Long,
    val authorName: String? = null,
    val role: String? = null,
    val shownName: String? = null,
    val area: String? = null
) : Serializable

data class UserInfo(
    val name: String,
    val nickname: String? = null,
    val credit: String = "极好",
    val visits: Int = 0,
    val hasAvatar: Boolean = false,
    val hasCover: Boolean = false,
    val followers: Int = 0,
    val following: Int = 0,
    val followed: Boolean = false,
    val lastSeen: Long = 0,
    val tags: List<String> = emptyList(),
    val listings: Int = 0,
    val sold: Int = 0,
    val reviews: Int = 0,
    val goodRate: Int = 100,
    val items: List<Good> = emptyList(),
    val reviewList: List<Review> = emptyList(),
    val events: List<Event> = emptyList(),
    val counts: ProfileCounts? = null
)

data class ProfileCounts(val bought: Int, val sold: Int, val favorites: Int)

data class Event(val type: String, val text: String, val at: Long, val goods: Int = 0, val review: Review? = null)

data class Message(val id: Int, val sender: String, val body: String, val at: Long = 0)

data class Account(val name: String, val token: String)

data class Page(val items: List<Good>, val total: Int, val more: Boolean)

val qualities = listOf("全新", "几乎全新", "轻微使用", "明显使用")
val areas = listOf("本校", "东校区", "西校区", "周边")
data class CategoryField(val key:String,val label:String,val options:List<String>,val multiple:Boolean)
data class CategoryNode(val id:String,val parent:String,val name:String,val fields:List<CategoryField>)

fun money(cents: Int): String = BigDecimal.valueOf(cents.toLong(), 2).stripTrailingZeros().toPlainString()

fun parsePrice(text: String): Int? {
    val value = text.toBigDecimalOrNull()
    if (value == null) return null
    val cents = try {
        value.movePointRight(2).intValueExact()
    } catch (e: ArithmeticException) {
        return null
    }
    return if (cents in 0..99999999) cents else null
}

val gson = Gson()

class ExpiredSession(message: String) : IllegalStateException(message)

/** 网络层：同步请求 + OkHttp enqueue 异步回调，全部使用匿名内部类。 */
object Api {
    const val base: String = BuildConfig.API_BASE
    val client = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS).writeTimeout(20, TimeUnit.SECONDS).build()
    private val uploadClient = client.newBuilder().readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS).build()

    fun request(path: String, token: String, body: Map<String, Any>?): Request {
        val builder = Request.Builder().url(base + path)
        if (token.isNotEmpty()) builder.header("Authorization", "Bearer " + token)
        if (body != null) {
            builder.post(RequestBody.create(MediaType.parse("application/json; charset=utf-8"), gson.toJson(body)))
        }
        return builder.build()
    }

    fun decode(code: Int, text: String, session: Boolean): JsonElement {
        val json = runCatching { JsonParser.parseString(text) }.getOrNull()
        val error = json?.takeIf { it.isJsonObject }?.asJsonObject?.get("error")
            ?.takeIf { it.isJsonPrimitive }?.asString
        if (code == 401 && session && error != null) throw ExpiredSession(error)
        if (code !in 200..299) {
            val message = when {
                code in 500..599 -> "服务暂时不可用，请稍后重试"
                error != null -> error
                code == 429 -> "请求太频繁，请稍后再试"
                else -> "请求失败，请稍后再试"
            }
            throw IllegalStateException(message)
        }
        if (json == null || json.isJsonNull) throw IllegalStateException("服务暂时不可用，请稍后重试")
        return json
    }

    fun call(path: String, token: String, body: Map<String, Any>?): JsonElement {
        val transport = if (BuildConfig.PUBLIC_NETWORK && body != null &&
            ("images" in body || "cover" in body)) uploadClient else client
        val response = transport.newCall(request(path, token, body)).execute()
        try {
            val text = response.body()!!.string()
            return decode(response.code(), text, token.isNotEmpty())
        } finally {
            response.close()
        }
    }

    fun goods(json: JsonElement): List<Good> {
        val array = json.asJsonArray
        val list = ArrayList<Good>()
        for (i in 0 until array.size()) {
            list.add(gson.fromJson(array.get(i), Good::class.java))
        }
        return list
    }

    fun page(json: JsonElement): Page {
        if (!json.isJsonObject) throw IllegalStateException("服务端版本不匹配")
        val root = json.asJsonObject
        return Page(goods(root.get("items")), root.get("total").asInt, root.get("more").asBoolean)
    }

    fun messages(path: String, token: String, body: Map<String, Any>?): List<Message> {
        val connection = URL(base + path).openConnection() as HttpURLConnection
        val array = try {
            connection.requestMethod = if (body == null) "GET" else "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Authorization", "Bearer " + token)
            if (body != null) {
                val payload = gson.toJson(body).toByteArray(Charsets.UTF_8)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setFixedLengthStreamingMode(payload.size)
                connection.outputStream.use { it.write(payload) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            decode(code, text, token.isNotEmpty()).asJsonArray
        } finally {
            connection.disconnect()
        }
        val list = ArrayList<Message>()
        for (i in 0 until array.size()) {
            list.add(gson.fromJson(array.get(i), Message::class.java))
        }
        return list
    }

    fun want(id: Int, token: String): JsonObject = call("/goods/" + id + "/want", token, emptyMap()).asJsonObject

    fun report(id: Int, token: String, reason: String, detail: String): JsonElement {
        val body = HashMap<String, Any>()
        body["reason"] = reason
        body["detail"] = detail
        return call("/goods/" + id + "/report", token, body)
    }

    fun raw(path: String, token: String): ByteArray? {
        val response = client.newCall(request(path, token, null)).execute()
        try {
            if (!response.isSuccessful) return null
            return response.body()?.bytes()
        } finally {
            response.close()
        }
    }

    fun profile(token: String): UserInfo = gson.fromJson(call("/profile", token, null), UserInfo::class.java)

    fun updateProfile(token: String, body: Map<String, Any>): UserInfo =
        gson.fromJson(call("/profile", token, body), UserInfo::class.java)

    fun user(token: String, name: String, visit: Boolean = true): UserInfo =
        gson.fromJson(call("/users/" + android.net.Uri.encode(name) + if (visit) "" else "?visit=0", token, null), UserInfo::class.java)

    fun connections(token: String, name: String, followers: Boolean, offset: Int): ConnectionPage {
        val kind = if (followers) "followers" else "following"
        val path = "/users/" + android.net.Uri.encode(name) + "/$kind?offset=$offset"
        return gson.fromJson(call(path, token, null), ConnectionPage::class.java)
    }

    fun orders(token: String, role: String): List<Order> {
        val array = call("/orders?role=" + role, token, null).asJsonArray
        val list = ArrayList<Order>()
        for (i in 0 until array.size()) list.add(gson.fromJson(array.get(i), Order::class.java))
        return list
    }

    fun order(token: String, goods: Int, buyer: String): Order? {
        val json = call("/goods/" + goods + "/order?buyer=" + java.net.URLEncoder.encode(buyer, "UTF-8"), token, null)
        return gson.fromJson(json, Order::class.java)
    }

    fun createOrder(token: String, goods: Int): Order =
        gson.fromJson(call("/goods/" + goods + "/order", token, emptyMap()), Order::class.java)

    // 防止付款前发出的请求或旧分页缓存把刚付款的商品重新放回列表。
    private val paidGoods = ConcurrentHashMap.newKeySet<Int>()
    fun paidLocally(good: Good): Boolean = good.id in paidGoods

    fun orderAction(token: String, id: Int, action: String): Order {
        val result = gson.fromJson(call("/orders/" + id + "/" + action, token, emptyMap()), Order::class.java)
        if (result.state in listOf("已付款", "已发货", "已完成")) paidGoods.add(result.goods)
        return result
    }

    fun orderDetail(token: String, id: Int): Order =
        gson.fromJson(call("/orders/" + id, token, null), Order::class.java)

    fun review(token: String, id: Int, rating: String, body: String): Order {
        val map = HashMap<String, Any>()
        map["rating"] = rating
        map["body"] = body
        return gson.fromJson(call("/orders/" + id + "/review", token, map), Order::class.java)
    }

    fun goodsReviews(token: String, goods: Int): List<Review> {
        val array = call("/goods/" + goods + "/reviews", token, null).asJsonArray
        val list = ArrayList<Review>()
        for (i in 0 until array.size()) list.add(gson.fromJson(array.get(i), Review::class.java))
        return list
    }

    fun peerRead(token: String, goods: Int, buyer: String): Int {
        val json = call("/goods/" + goods + "/peerread?buyer=" + java.net.URLEncoder.encode(buyer, "UTF-8"), token, null)
        return json.asJsonObject.get("last").asInt
    }

    fun view(token: String, goods: Int): Int =
        call("/goods/" + goods + "/view", token, emptyMap()).asJsonObject.get("views").asInt

    fun comments(token: String, goods: Int): List<Comment> {
        val array = call("/goods/" + goods + "/comments", token, null).asJsonArray
        val list = ArrayList<Comment>()
        for (i in 0 until array.size()) list.add(gson.fromJson(array.get(i), Comment::class.java))
        return list
    }

    fun addComment(token: String, goods: Int, body: String, parent: Int): Boolean {
        val map = HashMap<String, Any>()
        map["body"] = body
        map["parent"] = parent
        call("/goods/" + goods + "/comments", token, map)
        return true
    }

    fun removeComment(token: String, goods: Int, id: Int): Boolean {
        val map = HashMap<String, Any>()
        map["id"] = id
        call("/goods/" + goods + "/comments/remove", token, map)
        return true
    }

    fun follow(token: String, name: String): FollowState =
        gson.fromJson(call("/users/" + java.net.URLEncoder.encode(name, "UTF-8") + "/follow", token, emptyMap()), FollowState::class.java)

    @Volatile var cachedCatalog: List<CategoryNode> = emptyList()
        private set
    fun catalog(token: String): List<CategoryNode> =
        gson.fromJson(call("/categories/tree", token, null), Array<CategoryNode>::class.java)
            .toList().also { cachedCatalog = it }
}

/** 首页预取、个人中心与编辑页可同时请求资料。只在工作线程等待同一会话的在途请求。 */
internal object ProfileRequests {
    private val pending = ConcurrentHashMap<String, FutureTask<Result<UserInfo>>>()

    fun fetch(token: String): UserInfo {
        val task = FutureTask { runCatching { Api.profile(token) } }
        val existing = pending.putIfAbsent(token, task)
        if (existing != null) return existing.get().getOrThrow()
        try {
            task.run()
            return task.get().getOrThrow()
        } finally {
            pending.remove(token, task)
        }
    }
}

class Session(context: Context) {
    val prefs: SharedPreferences = context.getSharedPreferences("session", Context.MODE_PRIVATE)
    val user: String get() = prefs.getString("user", "").orEmpty()
    val token: String get() = prefs.getString("token", "").orEmpty()

    /** 仅保存当前登录账号的展示字段，退出即清空。 */
    fun profileSnapshot(): UserInfo? {
        val json = prefs.getString("profile_summary", null) ?: return null
        return runCatching { gson.fromJson(json, UserInfo::class.java) }.getOrNull()
            ?.takeIf { it.name == user && token.isNotEmpty() }
    }

    fun rememberProfile(info: UserInfo, requestToken: String) {
        if (requestToken.isEmpty() || token != requestToken || user != info.name) return
        val summary = UserInfo(name = info.name, nickname = info.nickname, credit = info.credit,
            visits = info.visits, hasAvatar = info.hasAvatar, hasCover = info.hasCover, listings = info.listings,
            counts = info.counts ?: profileSnapshot()?.counts)
        prefs.edit().putString("profile_summary", gson.toJson(summary)).apply()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore")
        store.load(null)
        val existing = store.getKey("market-credential", null) as SecretKey?
        if (existing != null) return existing
        val builder = KeyGenParameterSpec.Builder(
            "market-credential",
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
        builder.setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        builder.setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        generator.init(builder.build())
        return generator.generateKey()
    }

    fun save(account: Account, password: String, remember: Boolean) {
        val edit = prefs.edit().remove("profile_summary").remove("avatar_preview").remove("nickname").putString("user", account.name).putString("token", account.token).putBoolean("remember", remember)
        if (remember) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val encrypted = cipher.doFinal(password.toByteArray(Charsets.UTF_8))
            edit.putString("last", account.name)
            edit.putString("iv", Base64.encodeToString(cipher.iv, 2))
            edit.putString("cred", Base64.encodeToString(encrypted, 2))
        } else {
            edit.remove("last")
            edit.remove("cred")
            edit.remove("iv")
        }
        edit.apply()
    }

    fun recalled(): String {
        return try {
            val iv = Base64.decode(prefs.getString("iv", ""), 2)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(Base64.decode(prefs.getString("cred", ""), 2)), Charsets.UTF_8)
        } catch (e: Exception) {
            ""
        }
    }

    fun clear() {
        prefs.edit().remove("profile_summary").remove("avatar_preview").remove("nickname").remove("user").remove("token").apply()
    }
}

/** 本地 SQLite：收藏快照与留言缓存，离线可看。 */
class Cache private constructor(context: Context) : SQLiteOpenHelper(context, "market.db", null, 1) {
    companion object {
        @Volatile private var instance: Cache? = null
        fun of(context: Context): Cache {
            var cache = instance
            if (cache == null) {
                synchronized(Cache::class.java) {
                    cache = instance
                    if (cache == null) {
                        cache = Cache(context.applicationContext)
                        instance = cache
                    }
                }
            }
            return cache!!
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE fav(user TEXT,id INTEGER,data TEXT,price INTEGER,PRIMARY KEY(user,id))")
        db.execSQL("CREATE TABLE msg(user TEXT,goods INTEGER,buyer TEXT,id INTEGER,data TEXT,PRIMARY KEY(user,goods,buyer,id))")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {}

    private fun strings(sql: String, vararg args: String): List<String> {
        val list = ArrayList<String>()
        val cursor = readableDatabase.rawQuery(sql, arrayOf(*args))
        try {
            while (cursor.moveToNext()) list.add(cursor.getString(0))
        } finally {
            cursor.close()
        }
        return list
    }

    fun favorites(user: String): List<Good> {
        val rows = strings("SELECT data FROM fav WHERE user=? ORDER BY id DESC", user)
        val list = ArrayList<Good>()
        for (row in rows) list.add(gson.fromJson(row, Good::class.java))
        return list
    }

    @Synchronized fun syncFavorites(session: Session, add: List<Int>, remove: List<Int>): List<Good> {
        val user = session.user
        val token = session.token
        if (token.isEmpty()) throw IllegalStateException("请先登录")
        val store = Api.call("/health", token, null).asJsonObject.get("store").asString
        val flag = "favorites-imported:" + store + ":" + user
        val previous = favorites(user)
        val additions = ArrayList<Int>()
        if (!session.prefs.getBoolean(flag, false)) {
            for (good in previous) additions.add(good.id)
        }
        for (id in add) if (!additions.contains(id)) additions.add(id)
        val body = HashMap<String, Any>()
        if (additions.isNotEmpty() || remove.isNotEmpty()) {
            body["add"] = additions
            body["remove"] = remove
        }
        val request: Map<String, Any>? = if (body.isEmpty()) null else body
        val remote = Api.goods(Api.call("/favorites", token, request))
        val ids = HashSet<Int>()
        for (good in remote) ids.add(good.id)
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (good in previous) {
                if (!ids.contains(good.id)) db.delete("fav", "user=? AND id=?", arrayOf(user, good.id.toString()))
            }
            for (good in remote) {
                db.execSQL("INSERT OR IGNORE INTO fav VALUES(?,?,?,?)", arrayOf(user, good.id, gson.toJson(good), good.price))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        session.prefs.edit().putBoolean(flag, true).apply()
        return remote
    }

    fun update(user: String, good: Good, oldPrice: Int): Boolean {
        val values = android.content.ContentValues()
        values.put("price", good.price)
        values.put("data", gson.toJson(good))
        return writableDatabase.update("fav", values, "user=? AND id=? AND price=?", arrayOf(user, good.id.toString(), oldPrice.toString())) == 1
    }

    fun remember(user: String, goods: Int, buyer: String, messages: List<Message>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (message in messages) {
                db.execSQL("INSERT OR IGNORE INTO msg VALUES(?,?,?,?,?)", arrayOf(user, goods, buyer, message.id, gson.toJson(message)))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun threads(user: String, goods: Int): List<String> =
        strings("SELECT DISTINCT buyer FROM msg WHERE user=? AND goods=?", user, goods.toString())

    fun history(user: String, goods: Int, buyer: String): List<Message> {
        val rows = strings("SELECT data FROM msg WHERE user=? AND goods=? AND buyer=? ORDER BY id", user, goods.toString(), buyer)
        val list = ArrayList<Message>()
        for (row in rows) list.add(gson.fromJson(row, Message::class.java))
        return list
    }
}
