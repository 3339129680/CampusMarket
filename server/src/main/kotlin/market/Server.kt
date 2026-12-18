package market

import com.google.gson.*
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.*
import java.util.*
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

internal class Problem(val status: Int, message: String, val code: String = statusCode(status)) : RuntimeException(message)
internal fun statusCode(status: Int) = when (status) {
    400 -> "invalid_request"; 401 -> "unauthorized"; 403 -> "forbidden"; 404 -> "not_found"
    405 -> "method_not_allowed"; 409 -> "conflict"; 413 -> "payload_too_large"
    429 -> "too_many_attempts"; else -> if (status >= 500) "server_error" else "error"
}
internal fun fail(code: Int, message: String): Nothing = throw Problem(code,message)

/** 内存中的失败计数，按"账号+来源"限制连续登录尝试。 */
internal class Attempts(private val limit: Int = 5, private val window: Long = 5 * 60_000L) {
    private val fails = HashMap<String, MutableList<Long>>()
    private var nextPrune = 0L

    private fun keyFor(key: String, now: Long): String {
        if (now >= nextPrune) {
            fails.entries.removeIf { it.value.lastOrNull()?.let { time -> time <= now - window } != false }
            nextPrune = now + 60_000
        }
        return if (fails.size < 4096 || key in fails) key else ""
    }
    @Synchronized fun retryAfter(key: String, now: Long): Long {
        val bucket = keyFor(key, now)
        val list = fails[bucket] ?: return 0
        list.removeAll { it <= now - window }
        if (list.isEmpty()) { fails.remove(bucket); return 0 }
        if (list.size < limit) return 0
        return (list.first() + window - now).coerceAtLeast(1000)
    }
    @Synchronized fun record(key: String, now: Long) {
        val list = fails.getOrPut(keyFor(key, now)) { mutableListOf() }
        list.add(now)
        while (list.size > limit) list.removeAt(0)
    }
    @Synchronized fun remaining(key: String, now: Long): Int {
        val bucket = keyFor(key, now)
        val list = fails[bucket] ?: return limit
        list.removeAll { it <= now - window }
        if (list.isEmpty()) { fails.remove(bucket); return limit }
        return (limit - list.size).coerceAtLeast(0)
    }
    @Synchronized fun clear(key: String) { fails.remove(key) }
}
internal fun sessionTtl() = (System.getProperty("market.sessionDays")?.toLongOrNull() ?: 30L).coerceIn(1,365) * 86_400_000L
internal fun java.sql.Connection.purgeSessions(now: Long = System.currentTimeMillis()) {
    change("DELETE FROM sessions WHERE created>0 AND created<?",now - sessionTtl())
}
/** 请求里只信任客户端显式传入的参数名，取值前先解码。 */
internal fun queryParam(raw: String?, name: String): String? =
    raw.orEmpty().split('&').map { it.split('=',limit=2) }
        .firstOrNull { it.size==2 && it[0]==name }
        ?.let { runCatching { java.net.URLDecoder.decode(it[1],"UTF-8") }.getOrNull() }

internal fun JsonObject.field(name: String, max: Int = 120): String {
    val value = get(name)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
    if (value.isBlank() || value.length > max) fail(400,"请检查字段 " + name)
    return value
}
internal fun JsonObject.cents(): Int = field("price").toIntOrNull()?.takeIf { it in 1..99999999 } ?: fail(400,"价格超出范围")
internal fun Connection.statement(sql: String, args: Array<out Any?>): PreparedStatement =
    prepareStatement(sql).also { s -> args.forEachIndexed { i, v -> s.setObject(i+1,v) } }
internal fun Connection.change(sql: String, vararg args: Any?): Int = statement(sql,args).use { it.executeUpdate() }
internal fun Connection.rows(sql: String, vararg args: Any?): List<Map<String,Any?>> = statement(sql,args).use { s ->
    s.executeQuery().use { r -> buildList {
        while (r.next()) add((1..r.metaData.columnCount).associate { r.metaData.getColumnLabel(it) to r.getObject(it) })
    } }
}
internal fun Connection.one(sql: String,vararg args: Any?) = rows(sql,*args).firstOrNull() ?: fail(404,"记录不存在")
internal fun token() = UUID.randomUUID().toString()
internal fun digest(pass: String,salt: String): ByteArray = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
    .generateSecret(PBEKeySpec(pass.toCharArray(),salt.toByteArray(),100000,256)).encoded
internal fun Connection.initialize(demo: Boolean) {
    val ddl = listOf(
        "CREATE TABLE IF NOT EXISTS users(name TEXT PRIMARY KEY,salt TEXT NOT NULL,hash BLOB NOT NULL)",
        "CREATE TABLE IF NOT EXISTS sessions(token TEXT PRIMARY KEY,name TEXT NOT NULL,created INTEGER NOT NULL DEFAULT 0)",
        "CREATE TABLE IF NOT EXISTS goods(id INTEGER PRIMARY KEY,owner TEXT,title TEXT,category TEXT,price INTEGER,description TEXT,image BLOB,status TEXT DEFAULT '在售')",
        "CREATE TABLE IF NOT EXISTS messages(id INTEGER PRIMARY KEY,goods INTEGER,buyer TEXT,sender TEXT,body TEXT)",
        "CREATE TABLE IF NOT EXISTS meetings(id INTEGER PRIMARY KEY,goods INTEGER,buyer TEXT,place TEXT,at INTEGER,state TEXT)",
        "CREATE UNIQUE INDEX IF NOT EXISTS one_active ON meetings(goods) WHERE state='已预约'"
    )
    ddl.forEach { change(it) }
    if (demo && rows("SELECT name FROM users LIMIT 1").isEmpty()) {
        for (name in listOf("seller","buyer")) {
            val salt=token(); change("INSERT INTO users(name,salt,hash) VALUES(?,?,?)",name,salt,digest("Campus123",salt))
        }
        listOf(Triple("高等数学 · 上册","教材",3000),Triple("经济学原理","教材",5800),Triple("帆布笔袋","文具",1200),Triple("阅读台灯","生活",3500)).forEachIndexed { i,(title,cat,price) ->
            val photo=demoPhoto(i)
            change("INSERT INTO goods(owner,title,category,price,description,image) VALUES('seller',?,?,?,?,?)",title,cat,price,"校园闲置，可在图书馆面交。",photo)
        }
    }
}
internal class Market(private val db: Connection) {
    private val attempts=Attempts()
    private val registrations=Attempts(20,10*60_000L)
    fun handle(request: MarketRequest, body: JsonObject): Any = synchronized(db) {
        try {
            route(request, body).also { db.commit() }
        } catch (failure: Throwable) {
            db.rollback()
            throw failure
        }
    }

    private fun route(e: MarketRequest, b: JsonObject): Any = with(db) {
        val path=e.path.trim('/').split('/')
        val method=e.method
        if (path.first()=="manage") return adminRoute(e,path.drop(1),b)
        if (path.first()=="updates") return updateRoute(e, path)
        if (method=="GET" && path==listOf("health")) return mapOf("ready" to true,"store" to one("SELECT key FROM store_identity")["key"])
        if (method=="POST" && path[0] in listOf("login","register") && path.size==1) {
            val name=b.field("name",32); val pass=b.field("password",128)
            val ip=e.clientIp
            val throttle=name+"|"+ip
            if (path[0]=="login") attempts.retryAfter(throttle,System.currentTimeMillis()).let { wait ->
                if(wait>0) {
                    e.respondHeader("Retry-After",((wait+999)/1000).toString())
                    fail(429,"尝试次数过多，请 "+(wait+59999)/60000+" 分钟后再试")
                }
            }
            if (path[0]=="register") {
                val wait=registrations.retryAfter(ip,System.currentTimeMillis())
                if(wait>0) {
                    e.respondHeader("Retry-After",((wait+999)/1000).toString())
                    fail(429,"注册过于频繁，请 "+((wait+59999)/60000)+" 分钟后再试")
                }
                if (name.length<2 || name.any { it.isISOControl() }) fail(400,"用户名至少 2 位且不能含控制字符")
                if (e.online) registrations.record(ip, System.currentTimeMillis())
                if (pass.length < 4) fail(400,"密码至少 4 位")
                if (rows("SELECT name FROM users WHERE name=?",name).isNotEmpty()) fail(409,"用户名已存在")
                val salt=token(); change("INSERT INTO users(name,salt,hash) VALUES(?,?,?)",name,salt,digest(pass,salt))
                registrations.record(ip,System.currentTimeMillis())
            }
            fun wrong(): Nothing {
                if(path[0]=="login") {
                    attempts.record(throttle,System.currentTimeMillis())
                    val left=attempts.remaining(throttle,System.currentTimeMillis())
                    fail(401,if(left>0) "账号或密码错误，还可尝试 "+left+" 次" else "账号或密码错误")
                }
                fail(401,"账号或密码错误")
            }
            val user=rows("SELECT * FROM users WHERE name=?",name).firstOrNull() ?: wrong()
            if (!MessageDigest.isEqual(user["hash"] as ByteArray,digest(pass,user["salt"].toString()))) wrong()
            if(user["disabled"]==1) fail(403,"账号已停用："+user["reason"])
            attempts.clear(throttle)
            purgeSessions()
            val key=token(); change("INSERT INTO sessions VALUES(?,?,?)",key,name,System.currentTimeMillis())
            touch(name)
            return mapOf("token" to key,"name" to name)
        }
        val key=e.header("Authorization")?.removePrefix("Bearer ").orEmpty()
        val session=rows("SELECT name,created FROM sessions WHERE token=?",key).firstOrNull() ?: fail(401,"请重新登录")
        val created=(session["created"] as? Number)?.toLong() ?: 0L
        if(created>0 && System.currentTimeMillis()-created>sessionTtl()) fail(401,"登录已过期，请重新登录")
        val me=session["name"].toString()
        if (method=="POST" && path==listOf("logout")) { change("DELETE FROM sessions WHERE token=?",key); return emptyMap<String,String>() }
        if (path.first()=="profile") return profileRoute(e,path,b,me,method=="POST")
        if (path.first()=="users") return userRoute(e,path,me)
        if (path.first()=="orders") return orderRoute(e,path,b,me,method=="POST")
        if (method=="GET" && path==listOf("meetings")) return rows("SELECT m.*,g.title FROM meetings m JOIN goods g ON g.id=m.goods WHERE g.owner=? OR m.buyer=? ORDER BY m.id DESC",me,me)
        if(path==listOf("inbox") && method=="GET") return decorateThreads(me,inbox(me))
        if(path==listOf("mine") && method=="GET") return rows(listing+" WHERE owner=? ORDER BY id DESC",me)
        if(path==listOf("favorites")) {
            if(method=="POST") {
                val add=b.get("add")?.takeIf { it.isJsonArray }?.asJsonArray
                val remove=b.get("remove")?.takeIf { it.isJsonArray }?.asJsonArray
                if(add==null && remove==null) fail(400,"缺少收藏列表")
                if((add?.size() ?: 0)>200 || (remove?.size() ?: 0)>200) fail(400,"一次最多同步 200 件")
                if(add!=null) add.forEach { change("INSERT OR IGNORE INTO favorites SELECT ?,id FROM goods WHERE id=?",me,it.asInt) }
                if(remove!=null) remove.forEach { change("DELETE FROM favorites WHERE user=? AND goods=?",me,it.asInt) }
            } else if(method!="GET") fail(405,"方法无效")
            return rows(listing+" WHERE id IN (SELECT goods FROM favorites WHERE user=?) ORDER BY id DESC",me)
        }
        if (path.first()!="goods" && path.first()!="categories") fail(404,"接口不存在")
        if (method=="GET" && path==listOf("categories")) return rows("SELECT name,sort FROM categories WHERE active=1 ORDER BY sort,name")
        if (method=="GET" && path==listOf("categories","tree")) return catalog(activeOnly=true)
        if (path.size==1 && method=="GET") {
            val offset=(queryParam(e.query,"offset")?.toIntOrNull() ?: 0).coerceIn(0,100000)
            val limit=(queryParam(e.query,"limit")?.toIntOrNull() ?: 20).coerceIn(1,50)
            return browse(me,queryParam(e.query,"q").orEmpty().take(40),
                queryParam(e.query,"category").orEmpty().take(20),
                queryParam(e.query,"area").orEmpty().take(20),
                queryParam(e.query,"sort").orEmpty(),offset,limit,
                queryParam(e.query,"categoryId").orEmpty().take(80))
        }
        if (path.size==1 && method=="POST") return saveListing(me,b)
        val id=path.getOrNull(1)?.toIntOrNull() ?: fail(404,"商品不存在")
        val item=one(listing+" WHERE id=?",id)
        val owner=item["owner"].toString()
        if(path.size==2 && method=="GET") return item
        val action=path.getOrNull(2)
        if (method == "GET" && action == "image") {
            val image = imageAt(id, path.getOrNull(3)?.toIntOrNull() ?: 0)
            return if (queryParam(e.query, "thumb") == "1") cardThumbnail(image) else image
        }
        if(method=="POST" && action=="view") {
            if(me!=owner) change("UPDATE goods SET views=views+1 WHERE id=?",id)
            return mapOf("views" to one("SELECT views FROM goods WHERE id=?",id)["views"])
        }
        if(action=="comments") {
            if(method=="GET") return goodsComments(id,me)
            if(method=="POST") {
                if(item["blocked"]==1 || item["ownerDisabled"]==1) fail(409,"商品已受限，无法留言")
                if(path.getOrNull(3)=="remove") {
                    val cid=b.get("id")?.takeIf { it.isJsonPrimitive }?.asInt ?: fail(400,"缺少留言编号")
                    removeComment(me,id,cid)
                    return mapOf("ok" to true)
                }
                return addComment(me,id,b)
            }
            fail(405,"方法无效")
        }
        if(method=="GET" && action=="reviews") return goodsReviews(id)
        if(method=="GET" && action=="peerread") return mapOf("last" to peerRead(id, if(me==owner) (queryParam(e.query,"buyer") ?: fail(400,"缺少买家")) else me, me))
        if(method=="GET" && action=="order") {
            val buyer=if(me==owner) (queryParam(e.query,"buyer") ?: fail(400,"缺少买家")) else me
            return orderFor(id,buyer) ?: fail(404,"还没有订单")
        }
        if(action=="threads" && method=="GET" && me==owner) return rows("SELECT DISTINCT buyer FROM messages WHERE goods=?",id)
        if(action in listOf("messages","read") && method in listOf("GET","POST")) {
            val buyer=if(me!=owner) me else if(method=="GET") (queryParam(e.query,"buyer").orEmpty().take(32).ifEmpty { fail(400,"缺少买家") }) else b.field("buyer",32)
            if(me==owner && rows("SELECT id FROM messages WHERE goods=? AND buyer=? LIMIT 1",id,buyer).isEmpty() &&
                rows("SELECT id FROM orders WHERE goods=? AND buyer=? AND seller=? LIMIT 1",id,buyer,me).isEmpty()) fail(404,"尚无该买家的留言或订单")
            if(action=="read") {
                if(method!="POST") fail(405,"方法无效")
                val last=b.get("last")?.asInt ?: fail(400,"缺少消息编号")
                val bound=one("SELECT coalesce(max(id),0) AS last FROM messages WHERE goods=? AND buyer=?",id,buyer)["last"] as Number
                change("INSERT INTO reads VALUES(?,?,?,?) ON CONFLICT(user,goods,buyer) DO UPDATE SET last=max(last,excluded.last)",me,id,buyer,last.coerceIn(0,bound.toInt()))
                return mapOf("ok" to true)
            }
            if(method=="POST") change("INSERT INTO messages(goods,buyer,sender,body,at) VALUES(?,?,?,?,?)",id,buyer,me,b.field("body",500),System.currentTimeMillis())
            markReviewsSeen(me,id,if(me==owner) buyer else owner)
            return rows("SELECT id,sender,body,at FROM messages WHERE goods=? AND buyer=? ORDER BY id",id,buyer)
        }
        if(method!="POST") fail(404,"接口不存在")
        val restricted=item["blocked"]==1 || item["ownerDisabled"]==1
        if(action!="cancel" && action!="report" && restricted) fail(409,"商品已受限："+item["reason"])
        when(action) {
            "order" -> return createOrder(me,item)
            "want" -> {
                if(item["status"]!="在售" || item["hidden"]==1) fail(409,"商品当前不可想要")
                return toggleWant(me,id,owner)
            }
            "report" -> {
                if(me==owner) fail(400,"不能举报自己的商品")
                val reason=b.field("reason",20)
                if(reason !in listOf("虚假信息","违禁物品","价格欺诈","骚扰","其他")) fail(400,"举报类型无效")
                val detail=b.get("detail")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty().take(300)
                if(rows("SELECT id FROM reports WHERE goods=? AND reporter=? AND state='待处理'",id,me).isNotEmpty()) fail(409,"已提交过举报，正在等待处理")
                change("INSERT INTO reports(goods,reporter,reason,detail,state,at) VALUES(?,?,?,?,'待处理',?)",id,me,reason,detail,System.currentTimeMillis())
                return mapOf("ok" to true)
            }
            "edit","hide","show","price","sell" -> {
                if(me!=owner) fail(403,"仅卖家可以操作")
                if(item["offMarket"]==1) fail(409,"商品已付款或已售，不能再修改")
                if(action!="sell" && item["status"]=="已预约") fail(409,"请先取消有效预约")
                if(action=="edit") return saveListing(me,b,id)
                if(action in listOf("hide","show")) change("UPDATE goods SET hidden=?,revision=revision+1 WHERE id=?",if(action=="hide") 1 else 0,id)
                else if(action=="price") change("UPDATE goods SET price=?,revision=revision+1 WHERE id=?",b.cents(),id)
                else {
                    change("UPDATE goods SET status='已售' WHERE id=?",id)
                    change("UPDATE meetings SET state='已成交' WHERE goods=? AND state='已预约'",id)
                }
            }
            "reserve" -> {
                if(item["hidden"]==1) fail(409,"商品已下架")
                if(me==owner) fail(403,"不能预约自己的商品")
                val at=b.field("at").toLongOrNull() ?: fail(400,"时间无效")
                if(at<=System.currentTimeMillis()) fail(400,"请选择未来时间")
                val place=b.field("place",80)
                if(change("UPDATE goods SET status='已预约' WHERE id=? AND status='在售'",id)!=1) fail(409,"商品"+item["status"]+"，无法预约")
                change("INSERT INTO meetings(goods,buyer,place,at,state) VALUES(?,?,?,?,'已预约')",id,me,place,at)
            }
            "cancel" -> {
                if(change("UPDATE meetings SET state='已取消' WHERE goods=? AND (buyer=? OR ?=?) AND state='已预约'",id,me,me,owner)!=1) fail(409,"没有可取消的预约")
                change("UPDATE goods SET status='在售' WHERE id=?",id)
            }
            else -> fail(404,"接口不存在")
        }
        return one(listing+" WHERE id=?",id)
    }
}
/** WAL 让读不阻塞写，busy_timeout 兜住并发写冲突。须在事务外执行。 */
internal fun Connection.tune() {
    createStatement().use { s ->
        s.execute("PRAGMA journal_mode=WAL")
        s.execute("PRAGMA synchronous=NORMAL")
        s.execute("PRAGMA busy_timeout=5000")
    }
}

fun main(args: Array<String>) = launchMarket(args)
