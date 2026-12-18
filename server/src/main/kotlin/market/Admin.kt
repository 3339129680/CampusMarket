package market

import com.google.gson.JsonObject
import java.security.MessageDigest
import java.sql.Connection

private fun checkHost(e:MarketRequest) {
    val port=e.port
    val host=e.header("Host")
    if(host !in setOf("localhost:$port","127.0.0.1:$port")) fail(403,"请通过本机地址打开管理台")
}
internal data class AdminAsset(val contentType: String, val data: ByteArray)

internal fun adminAsset(e: MarketRequest): AdminAsset? {
    val file=when(e.path) {
        "/admin","/admin/" -> "index.html"
        "/admin/site.css" -> "site.css"
        "/admin/site.js" -> "site.js"
        "/admin/market.svg" -> "market.svg"
        "/admin/campus.svg" -> "campus.svg"
        else -> return null
    }
    checkHost(e)
    if(e.method!="GET") fail(405,"方法无效")
    val data=object {}.javaClass.getResourceAsStream("/admin/"+file)!!.use {it.readBytes()}
    val contentType = when(file.substringAfterLast('.')){
        "js" -> "application/javascript"
        "css" -> "text/css"
        "svg" -> "image/svg+xml"
        else -> "text/html"
    } + "; charset=utf-8"
    e.respondHeader("Content-Security-Policy","default-src 'self'; frame-ancestors 'none'; object-src 'none'; base-uri 'none'")
    e.respondHeader("X-Content-Type-Options","nosniff")
    e.respondHeader("Cache-Control","no-store")
    return AdminAsset(contentType, data)
}

private const val adminTtl=8*3600000L
private const val minAdminPasswordLength = 6

private fun validateAdminPassword(password: String) {
    if (password.length < minAdminPasswordLength) {
        fail(400, "管理员密码至少 ${minAdminPasswordLength} 位，可使用英文字母或数字")
    }
}

private val adminAttempts=Attempts(5,5*60000L)

internal fun Connection.adminRoute(e:MarketRequest,path:List<String>,b:JsonObject):Any {
    checkHost(e)
    e.respondHeader("Cache-Control","no-store")
    val post=e.method=="POST"
    val action=path.singleOrNull() ?: fail(404,"接口不存在")
    if(post) {
        val origin="http://"+e.header("Host")
        if(e.header("Origin")!=origin || e.header("X-Market-Client")!="console") fail(403,"管理请求来源无效")
    }
    val cookie=e.header("Cookie").orEmpty().split(';').map {it.trim()}.firstOrNull {it.startsWith("market_admin=")}?.substringAfter('=').orEmpty()
    val session=rows("""SELECT s.csrf,s.admin,a.role,a.disabled FROM admin_sessions s
        LEFT JOIN admins a ON a.name=s.admin WHERE s.key=? AND s.expires>?""",cookie,System.currentTimeMillis()).firstOrNull()
    val role=session?.get("role")?.toString().orEmpty()
    if(action=="session" && !post) return mapOf("setup" to rows("SELECT name FROM admins LIMIT 1").isEmpty(),
        "name" to session?.get("admin"),"role" to role.ifEmpty { null },"csrf" to session?.get("csrf"))
    if(post && action in listOf("setup","login")) {
        val name=b.field("name",32);val pass=b.field("password",128)
        val throttle="admin|"+name+"|"+(e.clientIp)
        val wait=adminAttempts.retryAfter(throttle,System.currentTimeMillis())
        if(wait>0) {
            e.respondHeader("Retry-After",((wait+999)/1000).toString())
            fail(429,"尝试次数过多，请 "+((wait+59999)/60000)+" 分钟后再试")
        }
        if(action=="setup") {
            if(rows("SELECT name FROM admins LIMIT 1").isNotEmpty()) fail(409,"管理员已初始化")
            if(name.length<3) fail(400,"管理员账号至少 3 位")
            validateAdminPassword(pass)
            val salt=token();change("INSERT INTO admins VALUES(?,?,?,'write',0,?)",name,salt,digest(pass,salt),System.currentTimeMillis())
        } else {
            val admin=rows("SELECT * FROM admins WHERE name=?",name).firstOrNull()
            if(admin==null || !MessageDigest.isEqual(admin["hash"] as ByteArray,digest(pass,admin["salt"].toString()))) {
                adminAttempts.record(throttle,System.currentTimeMillis())
                val left=adminAttempts.remaining(throttle,System.currentTimeMillis())
                fail(401,if(left>0) "管理员账号或密码错误，还可尝试 "+left+" 次" else "管理员账号或密码错误")
            }
            if(admin["disabled"]==1) fail(403,"该管理员已停用")
            adminAttempts.clear(throttle)
        }
        val next=token();val csrf=token()
        change("DELETE FROM admin_sessions WHERE expires<=?",System.currentTimeMillis())
        change("INSERT INTO admin_sessions VALUES(?,?,?,?)",next,csrf,System.currentTimeMillis()+adminTtl,name)
        e.respondHeader("Set-Cookie","market_admin=$next; Path=/manage; HttpOnly; SameSite=Strict; Max-Age=28800")
        val savedRole=one("SELECT role FROM admins WHERE name=?",name)["role"]
        return mapOf("csrf" to csrf,"name" to name,"role" to savedRole)
    }
    if(session==null) fail(401,"请登录管理台")
    if(session["disabled"]==1) fail(403,"该管理员已停用")
    if(post && e.header("X-CSRF-Token")!=session["csrf"]) fail(403,"管理令牌无效")
    if(post && role!="write" && action!="logout") fail(403,"只读管理员不能执行该操作")
    if(!post) return when(action) {
        "thumbnail" -> {
            val id = queryParam(e.query, "id")?.toIntOrNull() ?: fail(400, "商品编号无效")
            cardThumbnail(imageAt(id, 0))
        }
        "data" -> mapOf(
            "releases" to releaseList(),
            "canSeed" to (!e.online && role=="write"),
            "goods" to rows(listing+" ORDER BY id DESC"),
            "users" to rows("SELECT name,disabled,reason,(SELECT count(*) FROM goods WHERE owner=users.name AND $listed) AS listings FROM users ORDER BY name"),
            "meetings" to rows("SELECT m.*,g.title,g.owner FROM meetings m JOIN goods g ON m.goods=g.id ORDER BY m.id DESC"),
            "reports" to rows("SELECT r.*,g.title,g.owner FROM reports r JOIN goods g ON g.id=r.goods ORDER BY r.id DESC"),
            "categories" to catalog(activeOnly=false),
            "admins" to rows("SELECT name,role,disabled,created FROM admins ORDER BY name"),
            "audit" to rows("SELECT * FROM audit ORDER BY id DESC LIMIT 200"))
        "stats" -> mapOf(
            "goods" to one("SELECT count(*) AS c FROM goods")["c"],
            "onSale" to one("SELECT count(*) AS c FROM goods WHERE $listed")["c"],
            "users" to one("SELECT count(*) AS c FROM users")["c"],
            "meetings" to one("SELECT count(*) AS c FROM meetings WHERE state='已预约'")["c"],
            "reports" to one("SELECT count(*) AS c FROM reports WHERE state='待处理'")["c"],
            "wanted" to one("SELECT coalesce(sum(wants),0) AS c FROM goods")["c"],
            "days" to rows("""SELECT date(created/1000,'unixepoch','localtime') AS day,count(*) AS c
                FROM goods WHERE created>0 GROUP BY day ORDER BY day DESC LIMIT 7"""))
        else -> fail(404,"接口不存在")
    }
    if(action=="logout") {
        change("DELETE FROM admin_sessions WHERE key=?",cookie)
        e.respondHeader("Set-Cookie","market_admin=; Path=/manage; HttpOnly; SameSite=Strict; Max-Age=0")
        return mapOf("ok" to true)
    }
    val actor=session["admin"].toString()
    when(action) {
        "release" -> return manageRelease(b, actor, e.online)
        "moderate" -> return moderate(b,actor)
        "report" -> return handleReport(b,actor)
        "category" -> {
            val name=saveCatalogNode(b)
            audit(actor,"category",name,"update","编辑分类")
            return mapOf("ok" to true)
        }
        "reclassify" -> {
            val id=b.field("goods",12).toIntOrNull() ?: fail(400,"商品编号无效")
            val category=b.field("categoryId",80)
            reclassifyGood(id,category)
            audit(actor,"goods",id.toString(),"reclassify",category)
            return mapOf("ok" to true)
        }
        "password" -> {
            val old=b.field("oldPassword",128);val next=b.field("newPassword",128)
            validateAdminPassword(next)
            val row=rows("SELECT salt,hash FROM admins WHERE name=?",actor).firstOrNull() ?: fail(404,"管理员不存在")
            if(!MessageDigest.isEqual(row["hash"] as ByteArray,digest(old,row["salt"].toString()))) fail(401,"原密码错误")
            val salt=token()
            change("UPDATE admins SET salt=?,hash=? WHERE name=?",salt,digest(next,salt),actor)
            change("DELETE FROM admin_sessions WHERE admin=? AND key<>?",actor,cookie)
            audit(actor,"admin",actor,"restore","修改密码")
            return mapOf("ok" to true)
        }
        "admin" -> {
            val name=b.field("name",32)
            val mode=b.get("action")?.takeIf { it.isJsonPrimitive }?.asString ?: "create"
            val target=rows("SELECT name,role,disabled FROM admins WHERE name=?",name).firstOrNull()
            when(mode) {
                "create" -> {
                    val pass=b.field("password",128)
                    val nextRole=when(b.field("role",8)) {"read" -> "read";"write" -> "write";else -> fail(400,"角色无效")}
                    validateAdminPassword(pass)
                    if(target!=null) fail(409,"管理员已存在")
                    val salt=token();change("INSERT INTO admins VALUES(?,?,?,?,0,?)",name,salt,digest(pass,salt),nextRole,System.currentTimeMillis())
                    audit(actor,"admin",name,"restore","新增 "+nextRole+" 管理员")
                }
                "reset" -> {
                    val pass=b.field("password",128)
                    validateAdminPassword(pass)
                    if(target==null) fail(404,"管理员不存在")
                    val salt=token();change("UPDATE admins SET salt=?,hash=? WHERE name=?",salt,digest(pass,salt),name)
                    change("DELETE FROM admin_sessions WHERE admin=?",name)
                    audit(actor,"admin",name,"restore","重置密码")
                }
                "disable","enable" -> {
                    if(target==null) fail(404,"管理员不存在")
                    val on=mode=="disable"
                    if(on && name==actor) fail(400,"不能停用当前登录的账号")
                    if(on && target["role"]=="write") {
                        val writers=(rows("SELECT count(*) AS c FROM admins WHERE role='write' AND disabled=0").firstOrNull()?.get("c") as? Number)?.toInt() ?: 0
                        if(writers<=1) fail(409,"至少保留一个可写管理员")
                    }
                    change("UPDATE admins SET disabled=? WHERE name=?",if(on) 1 else 0,name)
                    if(on) change("DELETE FROM admin_sessions WHERE admin=?",name)
                    audit(actor,"admin",name,if(on)"restrict" else "restore",if(on)"停用管理员" else "启用管理员")
                }
                else -> fail(400,"操作无效")
            }
            return mapOf("ok" to true)
        }
        "seed" -> {
            if (e.online) fail(403, "公网库禁用演示数据")
            return mapOf("inserted" to seedDemo())
        }
    }
    fail(404,"接口不存在")
}

internal fun Connection.audit(actor:String,kind:String,target:String,action:String,reason:String) {
    change("INSERT INTO audit(at,actor,kind,target,action,reason) VALUES(?,?,?,?,?,?)",System.currentTimeMillis(),actor,kind,target,action,reason)
}

private fun Connection.moderate(b:JsonObject,actor:String):Any {
    val kind=b.field("kind");val target=b.field("target");val reason=b.field("reason",200)
    val enable=when(b.field("action")) {"restrict"->1;"restore"->0;else->fail(400,"操作无效")}
    val affected=when(kind) {
        "goods" -> {
            if(change("UPDATE goods SET blocked=?,reason=?,revision=revision+1 WHERE id=? AND blocked<>?",enable,reason,target,enable)!=1)fail(409,"商品状态已有变化")
            rows("SELECT id,goods FROM meetings WHERE goods=? AND state='已预约'",target)
        }
        "users" -> {
            if(change("UPDATE users SET disabled=?,reason=? WHERE name=? AND disabled<>?",enable,reason,target,enable)!=1)fail(409,"账号状态已有变化")
            if(enable==1)change("DELETE FROM sessions WHERE name=?",target)
            rows("SELECT id,goods FROM meetings WHERE state='已预约' AND (buyer=? OR goods IN (SELECT id FROM goods WHERE owner=?))",target,target)
        }
        else -> fail(400,"对象类型无效")
    }
    if(enable==1) affected.forEach { m ->
        change("UPDATE meetings SET state='已取消',reason=? WHERE id=?",reason,m["id"])
        change("UPDATE goods SET status='在售' WHERE id=? AND status='已预约'",m["goods"])
    }
    audit(actor,kind,target,if(enable==1)"restrict" else "restore",reason)
    return mapOf("ok" to true)
}

private fun Connection.handleReport(b:JsonObject,actor:String):Any {
    val id=b.get("id")?.asInt ?: fail(400,"缺少举报编号")
    val action=b.field("action")
    val report=one("SELECT goods FROM reports WHERE id=?",id)
    val goods=(report["goods"] as Number).toInt()
    if(action=="reject") {
        if(change("UPDATE reports SET state='已驳回' WHERE id=? AND state='待处理'",id)!=1) fail(409,"举报已处理")
        audit(actor,"report",id.toString(),"restore","驳回举报")
        return mapOf("ok" to true)
    }
    if(action!="handle") fail(400,"操作无效")
    val reason=b.field("reason",200)
    if(change("UPDATE reports SET state='已处理' WHERE id=? AND state='待处理'",id)!=1) fail(409,"举报已处理")
    change("UPDATE goods SET blocked=1,reason=?,revision=revision+1 WHERE id=?",reason,goods)
    rows("SELECT id FROM meetings WHERE goods=? AND state='已预约'",goods).forEach { m ->
        change("UPDATE meetings SET state='已取消',reason=? WHERE id=?",reason,m["id"])
    }
    change("UPDATE goods SET status='在售' WHERE id=? AND status='已预约'",goods)
    audit(actor,"report",id.toString(),"restrict",reason)
    return mapOf("ok" to true)
}

private data class Seed(val title:String,val category:String,val price:Int,val quality:String,val shipping:Int,val description:String,val wants:Int)

/** 幂等导入演示商品：只在首次调用时写入，图片取自 classpath 的 seed-*.jpg。 */
internal fun Connection.seedDemo():Int {
    if(rows("SELECT id FROM seed WHERE id=1").isNotEmpty()) return 0
    val areas=listOf("本校","东校区","西校区","周边")
    val seeds=listOf(
        Seed("三分妄想 爱弥斯 cos服 L码","服饰",68000,"全新",1,
            "【出】三分妄想爱弥斯 L码，全新仅试穿，吊牌和防尘袋都在。\n【配件】衣服+假发+配饰全套，无缺件。\n【尺码】L码，胸围 88-96 可穿。\n【原因】约的团取消了，回血刀出。\n爽快包邮，可小刀，不换，介意勿拍～",42),
        Seed("元梦星球 阿米娅 荧光叙梦 cos服 S码","服饰",46000,"几乎全新",1,
            "【出】元梦星球 阿米娅 荧光叙梦 S码，只穿过一次拍照，已清洗消毒。\n【配件】裙子+披风+手套+头饰，全套齐。\n【尺码】S码，160/84A 可穿。\n【备注】无勾丝无污渍，细节图可私聊，支持面交验货。\n不换不退，爽快包邮。",31),
        Seed("兔兔集装箱 明日方舟 荧光叙梦 遥 M码","服饰",52000,"几乎全新",0,
            "【出】兔兔集装箱 明日方舟 荧光叙梦-遥 M码。\n【状态】仅试穿，红纱裙无破损，蝴蝶结配件齐全。\n【尺码】M码，腰围 66-72。\n【说明】现货，本校可面交，外地包邮。\n可小刀，不换，谢谢～",18),
        Seed("三分妄想 明日方舟 cos服 联动丰川祥子 M码","服饰",78000,"全新",1,
            "【出】三分妄想×明日方舟 联动丰川祥子 M码，全新未拆封。\n【配件】上衣+裙子+腰封+发饰+袜子，全套。\n【尺码】M码。\n【原因】冲动消费，原价 900+ 入手，现回血出。\n包邮，可小刀，不换不退。",56),
        Seed("三分妄想 明日方舟 cos服 联动丰川祥子 L码","服饰",72000,"几乎全新",1,
            "【出】同款丰川祥子 L码，漫展穿过一次，成色很好。\n【配件】全套齐，假发可另加购。\n【尺码】L码。\n【备注】已清洗，无异味，细节图私聊。\n包邮出，可小刀，不换。",39),
        Seed("幻想黎明 明日方舟 克莱门莎 cos服 M码","服饰",65000,"几乎全新",0,
            "【出】幻想黎明 克莱门莎 M码，双十一入手，仅试穿。\n【配件】长裙+披肩+手套+头饰+袜套。\n【尺码】M码，裙摆偏长，165 以上更出片。\n【说明】本校可面交，外地包邮，可小刀。",24),
        Seed("Apple Watch S12 GPS 46mm","数码",218000,"几乎全新",0,
            "【出】Apple Watch S12 GPS 46mm 星光色，2026 年 3 月入。\n【状态】电池健康 98%，屏幕无划痕，功能全好。\n【配件】原装表带、充电线、包装盒都在。\n【说明】换了 Ultra 所以出，支持当面验机。\n可小刀，不换。",27),
        Seed("Apple Watch S12 GPS 42mm","数码",198000,"轻微使用",1,
            "【出】Apple Watch S12 GPS 42mm，日常通勤戴，成色 9 成。\n【状态】无磕碰，电池健康 95%。\n【配件】原盒+充电线+一条备用表带。\n【说明】已恢复出厂，可当面配对验机。\n包邮，可小刀。",15),
        Seed("iPad Pro 2025 512G","数码",789000,"几乎全新",1,
            "【出】iPad Pro 2025 512G 深空黑，M5 芯片。\n【状态】买来画画用，贴膜带壳，无划痕无维修。\n【配件】原装充电器+包装盒，保修到 2027 年。\n【说明】支持官网验机，本校当面交易优先。\n价格可小刀，不换。",12),
        Seed("iPad Pro 妙控键盘","数码",128000,"几乎全新",0,
            "【出】iPad Pro 妙控键盘 深空黑，磁吸悬浮款。\n【状态】用了一个月，键帽无油光，触控板灵敏。\n【说明】换了桌面套装所以出，可现场试打。\n本校自提优先，外地包邮。",8),
        Seed("Apple Pencil Pro","数码",62000,"全新",0,
            "【出】Apple Pencil Pro 原装，全新未拆，多买了一个。\n【说明】支持官网验真，可提供购买记录。\n【交易】本校面交，外地顺丰包邮。\n不议价，谢谢。",21),
        Seed("iPad Pro 11 英寸 256G","数码",568000,"轻微使用",1,
            "【出】iPad Pro 11 英寸 256G 深空灰，M4。\n【状态】屏幕无划痕，边框一处轻微磕碰，已拍细节图。\n【配件】原装充电器+盒子。\n【说明】因换 13 寸出，支持验机。\n包邮，可小刀，介意磕碰勿拍。",9))
    var n=0
    seeds.forEachIndexed { i,item ->
        val bytes=demoPhoto(i+4)
        change("INSERT INTO goods(owner,title,category,price,description,image,quality,shipping,area,created,wants) VALUES('seller',?,?,?,?,?,?,?,?,?,?)",
            item.title,item.category,item.price,item.description,bytes,
            item.quality,item.shipping,areas[i%areas.size],
            System.currentTimeMillis()-i*3600000L,item.wants)
        n++
    }
    if(n>0) change("INSERT INTO seed VALUES(1,?)",System.currentTimeMillis())
    if(n>0) assignUncategorized()
    return n
}
