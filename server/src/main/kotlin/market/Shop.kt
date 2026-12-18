package market

import com.google.gson.JsonObject
import java.sql.Connection
import java.util.Base64

private fun Connection.userRow(name: String): Map<String, Any?> =
    rows("""SELECT name,nickname,credit,visits,lastSeen,(avatar IS NOT NULL) AS hasAvatar,(cover IS NOT NULL) AS hasCover
        FROM users WHERE name=?""", name).firstOrNull() ?: fail(404, "用户不存在")

private fun Connection.reviewStats(name: String): Map<String, Any?> {
    val total = (rows("SELECT count(*) AS c FROM reviews WHERE target=?", name).firstOrNull()?.get("c") as? Number)?.toInt() ?: 0
    val good = (rows("SELECT count(*) AS c FROM reviews WHERE target=? AND rating='好评'", name).firstOrNull()?.get("c") as? Number)?.toInt() ?: 0
    val rate = if (total == 0) 100 else Math.round(good * 100.0 / total).toInt()
    return mapOf("reviews" to total, "goodRate" to rate)
}

/** 评价里不暴露完整账号，买家统一匿名，卖家保留首尾字。 */
private fun maskName(name: String): String {
    if (name.isEmpty()) return "匿名用户"
    if (name.length <= 3) return name.substring(0, 1) + "***"
    return name.substring(0, 1) + "***" + name.substring(name.length - 1)
}

internal fun Connection.visibleReviews(where: String, arg: Any): List<Map<String, Any?>> {
    val list = rows("""SELECT r.id,r.goods,r.order_id,r.author,r.target,r.rating,r.body,r.at,
        (SELECT nickname FROM users WHERE name=r.author) AS authorName,
        (SELECT o.buyer FROM orders o WHERE o.id=r.order_id) AS orderBuyer,
        (SELECT g.area FROM goods g WHERE g.id=r.goods) AS area
        FROM reviews r
        WHERE $where AND (SELECT count(*) FROM reviews x WHERE x.order_id=r.order_id)>=2
        ORDER BY r.id DESC LIMIT 60""", arg)
    val out = ArrayList<Map<String, Any?>>()
    for (row in list) {
        val author = row["author"].toString()
        val buyer = row["orderBuyer"]?.toString().orEmpty()
        val role = if (author == buyer) "买家" else "卖家"
        val shown = if (role == "买家") "匿名用户" else maskName(row["authorName"]?.toString().orEmpty())
        out.add(row + mapOf("role" to role, "shownName" to shown))
    }
    return out
}

internal fun Connection.profilePayload(name: String, me: String): Map<String, Any?> {
    val row = userRow(name)
    val listings = one("SELECT count(*) AS c FROM goods WHERE owner=? AND $listed", name)["c"]
    val sold = (rows("SELECT count(*) AS c FROM goods WHERE owner=? AND status='已售'", name).firstOrNull()?.get("c") as? Number)?.toInt() ?: 0
    val hasAvatar = (row["hasAvatar"] as? Number)?.toInt() == 1
    val hasCover = (row["hasCover"] as? Number)?.toInt() == 1
    val stats = reviewStats(name)
    val rate = (stats["goodRate"] as? Number)?.toInt() ?: 100
    return row + mapOf(
        "hasAvatar" to hasAvatar,
        "hasCover" to hasCover,
        "followers" to countFollowers(name),
        "following" to countFollowing(name),
        "followed" to (me != name && followingMe(me, name)),
        "tags" to profileTags(name, rate),
        "events" to profileEvents(name)
    ) + stats + mapOf("listings" to listings, "sold" to sold)
}

internal fun Connection.profileRoute(e: MarketRequest, path: List<String>, b: JsonObject, me: String, post: Boolean): Any {
    if (path.size == 1 && !post) {
        val orders = one("SELECT count(CASE WHEN buyer=? THEN 1 END) AS bought, count(CASE WHEN seller=? THEN 1 END) AS sold FROM orders WHERE buyer=? OR seller=?", me, me, me, me)
        val favorites = one("SELECT count(*) AS n FROM favorites f JOIN goods g ON g.id=f.goods WHERE f.user=?", me)["n"]
        return profilePayload(me, me) + ("counts" to (orders + ("favorites" to favorites)))
    }
    if (path.size == 1 && post) {
        if (b.has("nickname")) {
            val nickname = b.field("nickname", 16)
            if (nickname.length < 2) fail(400, "昵称至少 2 个字")
            if (rows("SELECT name FROM users WHERE nickname=? AND name<>?", nickname, me).isNotEmpty()) fail(409, "昵称已被占用")
            change("UPDATE users SET nickname=? WHERE name=?", nickname, me)
        }
        if (b.has("avatar")) {
            val bytes = try {
                Base64.getDecoder().decode(b.get("avatar").asString)
            } catch (e: IllegalArgumentException) {
                fail(400, "头像编码无效")
            }
            if (bytes.size !in 4..500000 || bytes[0] != (-1).toByte() || bytes[1] != (-40).toByte()) fail(400, "头像需小于 500 KB 的 JPEG")
            change("UPDATE users SET avatar=? WHERE name=?", bytes, me)
        }
        if (b.has("cover")) {
            val bytes = try {
                Base64.getDecoder().decode(b.get("cover").asString)
            } catch (e: IllegalArgumentException) {
                fail(400, "封面编码无效")
            }
            if (bytes.size !in 4..900000 || bytes[0] != (-1).toByte() || bytes[1] != (-40).toByte()) fail(400, "封面需小于 900 KB 的 JPEG")
            change("UPDATE users SET cover=? WHERE name=?", bytes, me)
        }
        return profilePayload(me, me)
    }
    fail(405, "方法无效")
}

internal fun Connection.userRoute(e: MarketRequest, path: List<String>, me: String): Any {
    val name = path.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: fail(404, "用户不存在")
    if (path.size == 3 && path[2] == "avatar") {
        val bytes = rows("SELECT avatar FROM users WHERE name=?", name).firstOrNull()?.get("avatar") as? ByteArray
            ?: fail(404, "没有头像")
        return bytes
    }
    if (path.size == 3 && path[2] == "cover") {
        val bytes = rows("SELECT cover FROM users WHERE name=?", name).firstOrNull()?.get("cover") as? ByteArray
            ?: fail(404, "没有封面")
        return bytes
    }
    if (path.size == 3 && (path[2] == "followers" || path[2] == "following")) {
        if (e.method != "GET") fail(405, "方法无效")
        val offset = (queryParam(e.query, "offset") ?: "0").toIntOrNull()?.takeIf { it >= 0 }
            ?: fail(400, "分页位置无效")
        return connections(name, path[2] == "followers", offset)
    }
    if (path.size == 3 && path[2] == "follow") {
        if (e.method != "POST") fail(405, "方法无效")
        return toggleFollow(me, name)
    }
    if (path.size != 2) fail(404, "接口不存在")
    val payload = HashMap<String, Any?>()
    payload.putAll(profilePayload(name, me))
    // 已售记录仍为卖出动态提供图片与价格，优先返回在售商品。
    val items = rows(listing + " WHERE owner=? AND $visible ORDER BY offMarket, id DESC LIMIT 80", name)
    payload["items"] = items
    payload["reviewList"] = visibleReviews("r.target=?", name)
    if (name != me && queryParam(e.query, "visit") != "0") change("UPDATE users SET visits=visits+1 WHERE name=?", name)
    return payload
}

private fun Connection.orderCards(me: String, where: String, value: Any) = rows("""
    SELECT o.*,g.title,g.area,g.revision,
      (SELECT nickname FROM users WHERE name=CASE WHEN o.buyer=? THEN o.seller ELSE o.buyer END) AS peerNickname,
      (SELECT count(*) FROM reviews r WHERE r.order_id=o.id) AS reviewCount,
      EXISTS(SELECT 1 FROM reviews r WHERE r.order_id=o.id AND r.author=?) AS reviewedByMe
    FROM orders o JOIN goods g ON g.id=o.goods WHERE $where ORDER BY o.id DESC
""", me, me, value)

internal fun Connection.orderRoute(e: MarketRequest, path: List<String>, b: JsonObject, me: String, post: Boolean): Any {
    if (path.size == 1 && !post) {
        val role = queryParam(e.query, "role").orEmpty()
        val column = if (role == "seller") "o.seller" else "o.buyer"
        return orderCards(me,"$column=?",me)
    }
    val id = path.getOrNull(1)?.toIntOrNull() ?: fail(404, "订单不存在")
    val order = orderCards(me,"o.id=?",id).firstOrNull()
        ?: fail(404, "订单不存在")
    val buyer = order["buyer"].toString()
    val seller = order["seller"].toString()
    if (me != buyer && me != seller) fail(403, "无权操作该订单")
    if (e.method == "GET" && path.size == 2) {
        return order + ("orderReviews" to visibleReviews("r.order_id=?", id))
    }
    val state = order["state"].toString()
    val action = path.getOrNull(2) ?: fail(404, "接口不存在")
    if (!post) fail(405, "方法无效")
    when (action) {
        "pay" -> {
            if (me != buyer) fail(403, "仅买家可以付款")
            if (state != "待付款") fail(409, "订单当前状态为" + state)
            change("UPDATE orders SET state='已付款',paid=? WHERE id=?", System.currentTimeMillis(), id)
        }
        "ship" -> {
            if (me != seller) fail(403, "仅卖家可以发货")
            if (state != "已付款") fail(409, "订单当前状态为" + state)
            change("UPDATE orders SET state='已发货',shipped=? WHERE id=?", System.currentTimeMillis(), id)
        }
        "confirm" -> {
            if (me != buyer) fail(403, "仅买家可以确认收货")
            if (state != "已发货") fail(409, "订单当前状态为" + state)
            change("UPDATE orders SET state='已完成',done=? WHERE id=?", System.currentTimeMillis(), id)
            change("UPDATE goods SET status='已售' WHERE id=?", order["goods"])
        }
        "review" -> {
            if (state != "已完成") fail(409, "确认收货后才能评价")
            val rating = b.field("rating", 4)
            if (rating !in listOf("好评", "中评", "差评")) fail(400, "请选择评价")
            val body = b.get("body")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty().take(200)
            val target = if (me == buyer) seller else buyer
            if (rows("SELECT id FROM reviews WHERE order_id=? AND author=?", id, me).isNotEmpty()) fail(409, "你已经评价过该订单")
            change("INSERT INTO reviews(goods,order_id,author,target,rating,body,at,seen) VALUES(?,?,?,?,?,?,?,1)",
                order["goods"], id, me, target, rating, body, System.currentTimeMillis())
            val count = (rows("SELECT count(*) AS c FROM reviews WHERE order_id=?", id).firstOrNull()?.get("c") as? Number)?.toInt() ?: 0
            if (count >= 2) change("UPDATE reviews SET seen=0 WHERE order_id=?", id)
        }
        else -> fail(404, "接口不存在")
    }
    return orderCards(me,"o.id=?",id).firstOrNull() ?: fail(404, "订单不存在")
}

internal fun Connection.goodsReviews(id: Int): List<Map<String, Any?>> = visibleReviews("r.goods=?", id)

internal fun Connection.orderFor(goods: Int, buyer: String): Map<String, Any?>? =
    rows("""SELECT o.*,g.title,(SELECT count(*) FROM reviews r WHERE r.order_id=o.id) AS reviewCount
        FROM orders o JOIN goods g ON g.id=o.goods WHERE o.goods=? AND o.buyer=? ORDER BY o.id DESC LIMIT 1""", goods, buyer).firstOrNull()

internal fun Connection.createOrder(me: String, item: Map<String, Any?>): Map<String, Any?> {
    val id = (item["id"] as Number).toInt()
    val owner = item["owner"].toString()
    if (me == owner) fail(403, "不能购买自己的商品")
    if (item["status"] != "在售" || item["hidden"] == 1) fail(409, "商品当前不可购买")
    if (rows("SELECT id FROM orders WHERE goods=? AND state IN ('待付款','已付款','已发货')", id).isNotEmpty()) fail(409, "该商品已有进行中的订单")
    change("INSERT INTO orders(goods,buyer,seller,price,state,at) VALUES(?,?,?,?,'待付款',?)", id, me, owner, item["price"], System.currentTimeMillis())
    change("UPDATE goods SET status='已预订' WHERE id=?", id)
    val orderId = (rows("SELECT last_insert_rowid() AS id").firstOrNull()?.get("id") as Number).toInt()
    return orderFor(id, me) ?: rows("SELECT * FROM orders WHERE id=?", orderId).firstOrNull()!!
}

/** 把与我有关的会话补上订单状态与未读评价数，供消息列表打标。 */
internal fun Connection.decorateThreads(me: String, list: List<Map<String, Any?>>): List<Map<String, Any?>> {
    val out = ArrayList<Map<String, Any?>>()
    for (row in list) {
        val goods = (row["goods"] as Number).toInt()
        val buyer = row["buyer"].toString()
        val owner = row["owner"].toString()
        val peer = if (buyer == me) owner else buyer
        val order = rows("SELECT state FROM orders WHERE goods=? AND buyer=? ORDER BY id DESC LIMIT 1", goods, buyer).firstOrNull()
        val fresh = (rows("""SELECT count(*) AS c FROM reviews r WHERE r.target=? AND r.goods=? AND r.author=? AND r.seen=0""",
            me, goods, peer).firstOrNull()?.get("c") as? Number)?.toInt() ?: 0
        val nickname = rows("SELECT nickname FROM users WHERE name=?", peer).firstOrNull()?.get("nickname")
        out.add(row + mapOf("orderState" to order?.get("state"), "newReviews" to fresh, "peerNickname" to nickname))
    }
    return out
}

internal fun Connection.peerRead(goods: Int, buyer: String, me: String): Int {
    val owner = rows("SELECT owner FROM goods WHERE id=?", goods).firstOrNull()?.get("owner")?.toString() ?: return 0
    val peer = if (me == buyer) owner else buyer
    return (rows("SELECT last FROM reads WHERE user=? AND goods=? AND buyer=?", peer, goods, buyer).firstOrNull()?.get("last") as? Number)?.toInt() ?: 0
}

internal fun Connection.markReviewsSeen(me: String, goods: Int, peer: String) {
    change("UPDATE reviews SET seen=1 WHERE target=? AND goods=? AND author=? AND seen=0", me, goods, peer)
}
