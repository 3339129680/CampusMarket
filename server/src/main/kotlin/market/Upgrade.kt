package market

import com.google.gson.JsonObject
import com.google.gson.Gson
import java.sql.Connection
import java.util.Base64
import java.io.File

internal const val visible = "hidden=0 AND blocked=0 AND owner NOT IN (SELECT name FROM users WHERE disabled=1)"
private const val sold = "status='已售' OR EXISTS(SELECT 1 FROM orders o WHERE o.goods=goods.id AND o.state='已完成')"
internal const val offMarket = "status='已售' OR EXISTS(SELECT 1 FROM orders o WHERE o.goods=goods.id AND o.state IN ('已付款','已发货','已完成'))"
internal const val listed = "$visible AND NOT ($offMarket)"
internal const val listing = """SELECT id,owner,title,category,price,description,status,quality,hidden,blocked,reason,revision,
    shipping,area,created,wants,work,role,views,
    category_id AS categoryId,attributes AS attributesJson,
    (SELECT name FROM category_nodes WHERE id=goods.category_id) AS categoryName,
    (SELECT p.name FROM category_nodes n JOIN category_nodes p ON p.id=n.parent WHERE n.id=goods.category_id) AS categoryRoot,
    ($sold) AS sold,
    ($offMarket) AS offMarket,
    (SELECT nickname FROM users WHERE name=owner) AS ownerNickname,
    (SELECT credit FROM users WHERE name=owner) AS ownerCredit,
    (SELECT disabled FROM users WHERE name=owner) AS ownerDisabled,
    (SELECT lastSeen FROM users WHERE name=owner) AS ownerSeen,
    (SELECT count(*) FROM favorites WHERE goods=id) AS favCount,
    (SELECT count(*) FROM comments WHERE goods=id) AS commentCount,
    (SELECT count(*)+1 FROM photos WHERE goods=id) AS photoCount FROM goods"""

internal fun Connection.prepareStore(file:String, online: Boolean = false) {
    val exists = rows("SELECT name FROM sqlite_master WHERE type='table' AND name='goods'").isNotEmpty()
    val version = (one("PRAGMA user_version")["user_version"] as Number).toInt()
    require(version <= 6) { "数据库版本高于当前程序" }
    val hasMode = rows("SELECT name FROM sqlite_master WHERE type='table' AND name='store_mode'").isNotEmpty()
    if (exists) {
        val onlineStore = hasMode && one("SELECT online FROM store_mode WHERE id=1")["online"] == 1
        require(onlineStore == online) { "数据库环境不匹配，请为公网实例使用独立数据库" }
    }
    if (exists && version < 6 && file != ":memory:") {
        val backup = File(file).absolutePath + ".before-v6-" + token() + ".db"
        prepareStatement("VACUUM INTO ?").use { it.setString(1,backup); it.execute() }
        println("升级备份已保存 " + backup)
    }
    autoCommit=false
    try {
        initialize(demo = !online)
        if(version < 2) fromV1ToV2()
        if(version < 3) fromV2ToV3()
        if(version < 4) fromV3ToV4()
        if(version < 5) fromV4ToV5()
        if(version < 6) upgradeCatalog()
        change("CREATE TABLE IF NOT EXISTS store_identity(id INTEGER PRIMARY KEY CHECK(id=1),key TEXT NOT NULL)")
        change("INSERT OR IGNORE INTO store_identity VALUES(1,?)",token())
        ensureCategories()
        ensureReleases()
        change("CREATE INDEX IF NOT EXISTS orders_goods_state ON orders(goods,state)")
        if (online) {
            change("CREATE TABLE IF NOT EXISTS store_mode(id INTEGER PRIMARY KEY CHECK(id=1),online INTEGER NOT NULL CHECK(online=1))")
            change("INSERT OR IGNORE INTO store_mode VALUES(1,1)")
        } else {
            if (version == 0) seedDemoProfiles()
            if (!exists) tagDemoQuality()
        }
        commit()
    } catch(e:Exception) { rollback();throw e }
}

/** v1 只有 users/sessions/goods/messages/meetings。 */
private fun Connection.fromV1ToV2() {
    listOf(
        "ALTER TABLE goods ADD COLUMN quality TEXT NOT NULL DEFAULT '未注明'",
        "ALTER TABLE goods ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE goods ADD COLUMN blocked INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE goods ADD COLUMN reason TEXT NOT NULL DEFAULT ''",
        "ALTER TABLE goods ADD COLUMN revision INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE users ADD COLUMN disabled INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE users ADD COLUMN reason TEXT NOT NULL DEFAULT ''",
        "ALTER TABLE meetings ADD COLUMN reason TEXT NOT NULL DEFAULT ''",
        "CREATE TABLE photos(goods INTEGER,pos INTEGER,data BLOB NOT NULL,PRIMARY KEY(goods,pos))",
        "CREATE TABLE favorites(user TEXT,goods INTEGER,PRIMARY KEY(user,goods))",
        "CREATE TABLE reads(user TEXT,goods INTEGER,buyer TEXT,last INTEGER,PRIMARY KEY(user,goods,buyer))",
        "CREATE INDEX conversation ON messages(goods,buyer,id)",
        "CREATE TABLE publish_keys(owner TEXT,key TEXT,goods INTEGER,PRIMARY KEY(owner,key))",
        "CREATE TABLE admin(id INTEGER PRIMARY KEY CHECK(id=1),salt TEXT,hash BLOB)",
        "CREATE TABLE admin_sessions(key TEXT PRIMARY KEY,csrf TEXT,expires INTEGER)",
        "CREATE TABLE audit(id INTEGER PRIMARY KEY,at INTEGER,actor TEXT,kind TEXT,target TEXT,action TEXT,reason TEXT)",
        "PRAGMA user_version=2"
    ).forEach { change(it) }
}

/** v3 增加包邮、校区、想要、举报、分类字典与多管理员。 */
private fun Connection.fromV2ToV3() {
    listOf(
        "ALTER TABLE goods ADD COLUMN shipping INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE goods ADD COLUMN area TEXT NOT NULL DEFAULT '本校'",
        "ALTER TABLE goods ADD COLUMN created INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE goods ADD COLUMN wants INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE admin_sessions ADD COLUMN admin TEXT NOT NULL DEFAULT 'admin'",
        "CREATE TABLE IF NOT EXISTS wants(goods INTEGER,user TEXT,PRIMARY KEY(goods,user))",
        "CREATE TABLE IF NOT EXISTS reports(id INTEGER PRIMARY KEY,goods INTEGER,reporter TEXT,reason TEXT,detail TEXT,state TEXT NOT NULL DEFAULT '待处理',at INTEGER NOT NULL DEFAULT 0)",
        "CREATE INDEX IF NOT EXISTS report_state ON reports(state,id)",
        "CREATE TABLE IF NOT EXISTS categories(name TEXT PRIMARY KEY,sort INTEGER NOT NULL DEFAULT 0,active INTEGER NOT NULL DEFAULT 1)",
        "CREATE TABLE IF NOT EXISTS admins(name TEXT PRIMARY KEY,salt TEXT NOT NULL,hash BLOB NOT NULL,role TEXT NOT NULL DEFAULT 'write',disabled INTEGER NOT NULL DEFAULT 0,created INTEGER NOT NULL DEFAULT 0)",
        "CREATE TABLE IF NOT EXISTS seed(id INTEGER PRIMARY KEY CHECK(id=1),at INTEGER NOT NULL)",
        "PRAGMA user_version=3"
    ).forEach { change(it) }
    change("UPDATE goods SET created=? WHERE created=0",System.currentTimeMillis())
    if(rows("SELECT name FROM sqlite_master WHERE type='table' AND name='admin'").isNotEmpty()) {
        change("INSERT OR IGNORE INTO admins(name,salt,hash,role,disabled,created) SELECT 'admin',salt,hash,'write',0,0 FROM admin WHERE id=1 AND salt IS NOT NULL")
    }
    ensureCategories()
}

private fun Connection.ensureCategories() {
    listOf("教材","文具","生活","数码","运动","服饰","其他").forEachIndexed { i,name ->
        change("INSERT OR IGNORE INTO categories(name,sort,active) VALUES(?,?,1)",name,i+1)
    }
}

/** v4 增加昵称、头像、信用、订单与双向评价。 */
private fun Connection.fromV3ToV4() {
    listOf(
        "ALTER TABLE users ADD COLUMN nickname TEXT NOT NULL DEFAULT ''",
        "ALTER TABLE users ADD COLUMN avatar BLOB",
        "ALTER TABLE users ADD COLUMN credit TEXT NOT NULL DEFAULT '极好'",
        "ALTER TABLE users ADD COLUMN visits INTEGER NOT NULL DEFAULT 0",
        """CREATE TABLE IF NOT EXISTS orders(id INTEGER PRIMARY KEY,goods INTEGER NOT NULL,buyer TEXT NOT NULL,
            seller TEXT NOT NULL,price INTEGER NOT NULL,state TEXT NOT NULL DEFAULT '待付款',at INTEGER NOT NULL,
            paid INTEGER NOT NULL DEFAULT 0,shipped INTEGER NOT NULL DEFAULT 0,done INTEGER NOT NULL DEFAULT 0)""",
        "CREATE UNIQUE INDEX IF NOT EXISTS one_open_order ON orders(goods) WHERE state IN ('待付款','已付款','已发货')",
        """CREATE TABLE IF NOT EXISTS reviews(id INTEGER PRIMARY KEY,goods INTEGER NOT NULL,order_id INTEGER NOT NULL,
            author TEXT NOT NULL,target TEXT NOT NULL,rating TEXT NOT NULL,body TEXT NOT NULL,at INTEGER NOT NULL,
            seen INTEGER NOT NULL DEFAULT 0,UNIQUE(order_id,author))""",
        "CREATE INDEX IF NOT EXISTS review_target ON reviews(target,id)",
        "CREATE INDEX IF NOT EXISTS review_goods ON reviews(goods,id)",
        "ALTER TABLE messages ADD COLUMN at INTEGER NOT NULL DEFAULT 0",
        "PRAGMA user_version=4"
    ).forEach { change(it) }
    change("UPDATE users SET nickname=name WHERE nickname=''")

}

/** v5 增加作品/角色/浏览、关注、公开留言与封面。 */
private fun Connection.fromV4ToV5() {
    listOf(
        "ALTER TABLE users ADD COLUMN cover BLOB",
        "ALTER TABLE users ADD COLUMN lastSeen INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE goods ADD COLUMN work TEXT NOT NULL DEFAULT ''",
        "ALTER TABLE goods ADD COLUMN role TEXT NOT NULL DEFAULT ''",
        "ALTER TABLE goods ADD COLUMN views INTEGER NOT NULL DEFAULT 0",
        """CREATE TABLE IF NOT EXISTS comments(id INTEGER PRIMARY KEY,goods INTEGER NOT NULL,author TEXT NOT NULL,
            parent INTEGER NOT NULL DEFAULT 0,body TEXT NOT NULL,at INTEGER NOT NULL)""",
        "CREATE INDEX IF NOT EXISTS comment_goods ON comments(goods,id)",
        "CREATE TABLE IF NOT EXISTS follows(follower TEXT NOT NULL,target TEXT NOT NULL,at INTEGER NOT NULL,PRIMARY KEY(follower,target))",
        "PRAGMA user_version=5"
    ).forEach { change(it) }
}

private fun Connection.seedDemoProfiles() {
    listOf("seller", "buyer").forEachIndexed { i, name ->
        change("UPDATE users SET avatar=?,cover=? WHERE name=?",demoPhoto(16+i),demoPhoto(18+i),name)
    }
}

private fun Connection.tagDemoQuality() {
    change("UPDATE goods SET quality=CASE id WHEN 1 THEN '轻微使用' WHEN 2 THEN '几乎全新' WHEN 3 THEN '轻微使用' ELSE '几乎全新' END")
}

internal fun Connection.imageAt(id:Int,pos:Int):ByteArray {
    val row=if(pos==0) one("SELECT image AS data FROM goods WHERE id=?",id)
        else one("SELECT data FROM photos WHERE goods=? AND pos=?",id,pos)
    return row["data"] as ByteArray
}

internal fun Connection.saveListing(me:String,b:JsonObject,id:Int?=null):Map<String,Any?> {
    val key=b.get("requestKey")?.asString
    if(id==null && key!=null) rows("SELECT goods AS id FROM publish_keys WHERE owner=? AND key=?",me,key).firstOrNull()?.let {return it}
    val quality=if(b.has("images")) b.field("quality",12) else "未注明"
    if(quality !in listOf("全新","几乎全新","轻微使用","明显使用","未注明") || (id==null && b.has("images") && quality=="未注明")) fail(400,"请选择成色")
    val entries=if(b.has("images")) b["images"].asJsonArray.toList() else listOf(b.get("image") ?: fail(400,"请选择商品图片"))
    if(entries.size !in 1..6) fail(400,"每件商品需要 1 至 6 张图片")
    val images=entries.map { entry ->
        if(entry.isJsonPrimitive && entry.asJsonPrimitive.isNumber && id!=null) imageAt(id,entry.asInt)
        else {
            val bytes=try { Base64.getDecoder().decode(entry.asString) } catch(e:IllegalArgumentException){fail(400,"图片编码无效")}
            if(bytes.size !in 4..2000000 || bytes[0]!=(-1).toByte() || bytes[1]!=(-40).toByte()) fail(400,"需要小于 2 MB 的 JPEG 图片")
            bytes
        }
    }
    val title=b.field("title",60);val price=b.cents();val desc=b.field("description",800)
    val explicitCategory=b.has("categoryId")
    val selected=if(explicitCategory){
        val categoryId=b.field("categoryId",80)
        if(categoryId.endsWith("-unsorted")) fail(400,"请为商品选择具体的二级分类")
        if(quality=="未注明") fail(400,"请选择成色")
        chooseCategory(categoryId)
    } else null
    val category=selected?.let(::legacyName) ?: b.field("category",12)
    if(!explicitCategory && id==null && rows("SELECT name FROM categories WHERE name=? AND active=1",category).isEmpty()) fail(400,"分类不存在或已停用")
    val previous=if(!explicitCategory && id!=null)one("SELECT category,category_id,attributes FROM goods WHERE id=?",id) else null
    val sameLegacy=previous?.get("category")==category
    val nodeId=selected?.get("id")?.toString()
        ?: (if(sameLegacy)previous?.get("category_id")?.toString() else null)
        ?: legacyCategoryId(category,title)
    val shipping=if(b.get("shipping")?.asInt==1) 1 else 0
    val area=b.get("area")?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() } ?: "本校"
    val template=one("SELECT template FROM category_nodes WHERE id=?",nodeId)["template"].toString()
    val incoming=if(explicitCategory)b else JsonObject().apply {
        val raw=if(sameLegacy)Gson().fromJson(previous?.get("attributes").toString(),JsonObject::class.java) else JsonObject()
        for(field in listOf("work","role")) if(b.has(field)) {
            val value=b[field].takeIf { it.isJsonPrimitive }?.asString?.trim()?.take(20)
            raw.add(field,Gson().toJsonTree(listOfNotNull(value)))
        }
        add("attributes",raw)
    }
    val attributes=catalogAttributes(template,incoming)
    fun textField(name:String)=attributes[name]?.firstOrNull()
        ?: if(explicitCategory)"" else b.get(name)?.takeIf {it.isJsonPrimitive}?.asString?.trim()?.take(20).orEmpty()
    val work=textField("work")
    val role=textField("role")
    val item=if(id==null){
        change("INSERT INTO goods(owner,title,category,price,description,image,quality,shipping,area,created,wants,work,role) VALUES(?,?,?,?,?,?,?,?,?,?,0,?,?)",
            me,title,category,price,desc,images.first(),quality,shipping,area,System.currentTimeMillis(),work,role)
        (one("SELECT last_insert_rowid() AS id")["id"] as Number).toInt()
    }else{
        val version=b.get("revision")?.asInt ?: fail(400,"缺少商品版本")
        if(change("UPDATE goods SET title=?,category=?,price=?,description=?,image=?,quality=?,shipping=?,area=?,work=?,role=?,revision=revision+1 WHERE id=? AND revision=?",
                title,category,price,desc,images.first(),quality,shipping,area,work,role,id,version)!=1)fail(409,"商品已有更新，请重新打开编辑页")
        change("DELETE FROM photos WHERE goods=?",id)
        id
    }
    change("UPDATE goods SET category_id=?,attributes=? WHERE id=?",nodeId,Gson().toJson(attributes),item)
    images.drop(1).forEachIndexed { i, bytes->change("INSERT INTO photos VALUES(?,?,?)",item,i+1,bytes) }
    if(id==null && key!=null) change("INSERT INTO publish_keys VALUES(?,?,?)",me,key,item)
    return one(listing+" WHERE id=?",item)
}

/** 首页与搜索共用的分页查询：关键词、分类、校区、排序都在服务端完成。 */
internal fun Connection.browse(me:String,q:String,category:String,area:String,sort:String,offset:Int,limit:Int,categoryId:String=""):Map<String,Any?> {
    // 待付款仍可浏览。付款后退出公共列表，确认收货才计入已售记录。
    val where = StringBuilder(" WHERE $listed")
    val args=mutableListOf<Any?>()
    if(q.isNotEmpty()) { where.append(" AND (title LIKE ? OR description LIKE ?)"); args.add("%"+q+"%"); args.add("%"+q+"%") }
    if(categoryId.isNotEmpty()) {
        where.append(" AND category_id IN (SELECT id FROM category_nodes WHERE id=? OR parent=?)")
        args.add(categoryId);args.add(categoryId)
    } else if(category.isNotEmpty() && category!="全部") { where.append(" AND category=?"); args.add(category) }
    if(area.isNotEmpty() && area!="全部") { where.append(" AND area=?"); args.add(area) }
    val total=(one("SELECT count(*) AS c FROM goods"+where,*args.toTypedArray())["c"] as Number).toInt()
    val order=when(sort) {
        "priceAsc" -> " ORDER BY price ASC,id DESC"
        "priceDesc" -> " ORDER BY price DESC,id DESC"
        "wants" -> " ORDER BY wants DESC,id DESC"
        else -> " ORDER BY id DESC"
    }
    val list=rows(listing+where+order+" LIMIT ? OFFSET ?",*(args+listOf(limit,offset)).toTypedArray())
    val wanted=wantedIds(me,list)
    val items=list.map { row -> row + ("wanted" to wanted.contains((row["id"] as Number).toInt())) }
    return mapOf("items" to items,"total" to total,"offset" to offset,"more" to (offset+items.size<total))
}

internal fun Connection.wantedIds(me:String,list:List<Map<String,Any?>>):Set<Int> {
    if(list.isEmpty()) return emptySet()
    val ids=list.joinToString(",") { (it["id"] as Number).toString() }
    return rows("SELECT goods FROM wants WHERE user=? AND goods IN ("+ids+")",me).map { (it["goods"] as Number).toInt() }.toSet()
}

internal fun Connection.toggleWant(me:String,id:Int,owner:String):Map<String,Any?> {
    if(me==owner) fail(400,"不能对自己的商品点想要")
    val exists=rows("SELECT 1 AS x FROM wants WHERE goods=? AND user=?",id,me).isNotEmpty()
    if(exists) {
        change("DELETE FROM wants WHERE goods=? AND user=?",id,me)
        change("UPDATE goods SET wants=max(wants-1,0) WHERE id=?",id)
    } else {
        change("INSERT INTO wants VALUES(?,?)",id,me)
        change("UPDATE goods SET wants=wants+1 WHERE id=?",id)
    }
    val updated=rows("SELECT wants FROM goods WHERE id=?",id).firstOrNull() ?: fail(404,"更新后读不到商品")
    return mapOf("wanted" to !exists,"wants" to updated["wants"])
}

internal fun Connection.inbox(user:String)=rows("""
    SELECT m.goods,m.buyer,g.title,g.owner,m.body,m.id,m.at AS lastAt,
    (SELECT count(*) FROM messages x WHERE x.goods=m.goods AND x.buyer=m.buyer AND x.sender<>?
      AND x.id>coalesce((SELECT last FROM reads WHERE user=? AND goods=m.goods AND buyer=m.buyer),0)) AS unread
    FROM messages m JOIN goods g ON g.id=m.goods
    WHERE (m.buyer=? OR g.owner=?) AND m.id=(SELECT max(id) FROM messages x WHERE x.goods=m.goods AND x.buyer=m.buyer)
    ORDER BY m.id DESC""",user,user,user,user).map { it + ("item" to one(listing+" WHERE id=?",it["goods"])) }
