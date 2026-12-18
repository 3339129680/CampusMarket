package market

import com.google.gson.JsonObject
import java.sql.Connection

/** 公开留言：两层结构，顶层 parent=0，回复指向顶层编号。 */
internal fun Connection.goodsComments(goods: Int, me: String): List<Map<String, Any?>> {
    val owner = rows("SELECT owner FROM goods WHERE id=?", goods).firstOrNull()?.get("owner")?.toString().orEmpty()
    val list = rows("""SELECT c.id,c.author,c.parent,c.body,c.at,
        (SELECT nickname FROM users WHERE name=c.author) AS authorName
        FROM comments c WHERE c.goods=? ORDER BY c.id""", goods)
    val out = ArrayList<Map<String, Any?>>()
    for (row in list) {
        val author = row["author"].toString()
        out.add(row + mapOf("mine" to (author == me), "canDelete" to (author == me || me == owner)))
    }
    return out
}

internal fun Connection.addComment(me: String, goods: Int, b: JsonObject): Map<String, Any?> {
    if (rows("SELECT id FROM goods WHERE id=?", goods).isEmpty()) fail(404, "商品不存在")
    val body = b.field("body", 300)
    if (body.isEmpty()) fail(400, "留言不能为空")
    val parent = b.get("parent")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
    if (parent > 0 && rows("SELECT id FROM comments WHERE id=? AND goods=?", parent, goods).isEmpty()) fail(404, "留言不存在")
    change("INSERT INTO comments(goods,author,parent,body,at) VALUES(?,?,?,?,?)",
        goods, me, parent, body, System.currentTimeMillis())
    return mapOf("ok" to true)
}

internal fun Connection.removeComment(me: String, goods: Int, id: Int) {
    val row = rows("SELECT author FROM comments WHERE id=? AND goods=?", id, goods).firstOrNull() ?: fail(404, "留言不存在")
    val owner = rows("SELECT owner FROM goods WHERE id=?", goods).firstOrNull()?.get("owner")?.toString().orEmpty()
    if (row["author"] != me && me != owner) fail(403, "无权删除该留言")
    change("DELETE FROM comments WHERE id=? OR parent=?", id, id)
}

private const val followersFrom = "FROM follows f JOIN users u ON u.name=f.follower WHERE f.target=? AND u.disabled=0"
private const val followingFrom = "FROM follows f JOIN users u ON u.name=f.target WHERE f.follower=? AND u.disabled=0"

internal fun Connection.countFollowers(name: String): Int =
    (one("SELECT count(*) AS c $followersFrom", name)["c"] as Number).toInt()

internal fun Connection.countFollowing(name: String): Int =
    (one("SELECT count(*) AS c $followingFrom", name)["c"] as Number).toInt()

internal fun Connection.connections(name: String, followers: Boolean, offset: Int): Map<String, Any> {
    one("SELECT 1 FROM users WHERE name=? AND disabled=0", name)
    val from = if (followers) followersFrom else followingFrom
    val size = 40
    val people = rows("SELECT u.name,u.nickname $from ORDER BY f.at DESC,u.name LIMIT ? OFFSET ?",
        name, size + 1, offset)
    return mapOf("items" to people.take(size), "more" to (people.size > size))
}

internal fun Connection.toggleFollow(me: String, target: String): Map<String, Any?> {
    if (me == target) fail(400, "不能关注自己")
    if (rows("SELECT name FROM users WHERE name=? AND disabled=0", target).isEmpty()) fail(404, "用户不存在")
    val exists = rows("SELECT 1 AS x FROM follows WHERE follower=? AND target=?", me, target).isNotEmpty()
    if (exists) change("DELETE FROM follows WHERE follower=? AND target=?", me, target)
    else change("INSERT INTO follows VALUES(?,?,?)", me, target, System.currentTimeMillis())
    return mapOf("following" to !exists, "followers" to countFollowers(target), "followingCount" to countFollowing(target))
}

internal fun Connection.followingMe(me: String, target: String): Boolean =
    rows("SELECT 1 AS x FROM follows WHERE follower=? AND target=?", me, target).isNotEmpty()

/** 主页标签：好评率、属地取常卖校区、常卖分类。 */
internal fun Connection.profileTags(name: String, rate: Int): List<String> {
    val tags = ArrayList<String>()
    tags.add("好评率 " + rate + "%")
    val area = rows("SELECT area,count(*) AS c FROM goods WHERE owner=? AND area<>'' GROUP BY area ORDER BY c DESC LIMIT 1", name)
        .firstOrNull()?.get("area")?.toString().orEmpty()
    tags.add("IP " + if (area.isEmpty()) "本校" else area)
    val category = rows("SELECT category,count(*) AS c FROM goods WHERE owner=? GROUP BY category ORDER BY c DESC LIMIT 1", name)
        .firstOrNull()?.get("category")?.toString().orEmpty()
    if (category.isNotEmpty()) tags.add("常卖 " + category)
    return tags
}

/** 最近活跃：登录或进入个人主页时刷新，用于“N 分钟前来过”。 */
internal fun Connection.touch(name: String) {
    change("UPDATE users SET lastSeen=? WHERE name=?", System.currentTimeMillis(), name)
}

/** 评价随对应的成交事件展示，时间线以成交时间为准。 */
internal fun Connection.profileEvents(name: String): List<Map<String, Any?>> {
    val events = ArrayList<Map<String, Any?>>()
    for (row in rows("SELECT id,title,created FROM goods WHERE owner=? AND hidden=0 AND blocked=0", name)) {
        events.add(mapOf("type" to "上新", "goods" to row["id"], "text" to ("上新了「" + row["title"] + "」"),
            "at" to row["created"]))
    }
    val buyerReviews = visibleReviews("""r.target=? AND EXISTS (
        SELECT 1 FROM orders o WHERE o.id=r.order_id AND o.seller=r.target
            AND o.buyer=r.author AND o.goods=r.goods AND o.state='已完成'
    )""", name).associateBy { it["order_id"] }
    for (row in rows("""SELECT g.id AS goods,g.title,o.id AS orderId,o.done FROM orders o JOIN goods g ON g.id=o.goods
        WHERE o.seller=? AND o.state='已完成'""", name)) {
        events.add(mapOf("type" to "卖出", "goods" to row["goods"], "text" to ("卖出了「" + row["title"] + "」"),
            "at" to row["done"], "review" to buyerReviews[row["orderId"]]))
    }
    events.sortWith(compareByDescending { (it["at"] as? Number)?.toLong() ?: 0L })
    return events
}
