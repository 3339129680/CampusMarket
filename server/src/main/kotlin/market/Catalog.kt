package market

import com.google.gson.Gson
import com.google.gson.JsonObject
import java.sql.Connection
import java.util.UUID

private val catalogJson = Gson()
internal data class CatalogField(val key:String,val label:String,val options:List<String> = emptyList(),val multiple:Boolean = false)
private val brand = CatalogField("brand","品牌")
private val work = CatalogField("work","ACG作品")
private val role = CatalogField("role","角色")
private val digital = listOf(brand,CatalogField("model","型号"))
private val gaming = listOf(CatalogField("platform","平台",listOf("Switch","PlayStation","Xbox","PC","移动端","其他")),CatalogField("game","游戏名称"))
private val cosplay = listOf(brand,work,role,
    CatalogField("clothing","服饰分类",listOf("男装","女装","兽装","机甲","童装","其他")),
    CatalogField("sizes","尺码",listOf("2XS及以下","XS","S","M","L","XL","2XL","3XL及以上","均码","定制尺寸"),true),
    CatalogField("set","是否套装",listOf("是","否")),
    CatalogField("style","款式",listOf("上衣","裤子","套装","裙子","披风","其他")))
private fun fields(template:String?) = when(template) {
    "cosplay" -> cosplay
    "acg" -> listOf(brand,work,role)
    "game" -> gaming
    "digital" -> digital
    else -> emptyList()
}
private data class Group(val id:String,val label:String,val children:List<Triple<String,String,String>>)
private fun leaf(id:String,label:String,template:String="")=Triple(id,label,template)
private val groups=listOf(
    Group("acg","动漫与 Cosplay",listOf(leaf("cosplay-clothes","Cosplay服装","cosplay"),leaf("cosplay-wig","Cosplay假发","acg"),leaf("cosplay-prop","Cosplay道具","acg"),leaf("acg-merch","动漫周边","acg"))),
    Group("games","游戏",listOf(leaf("game-console","游戏主机","game"),leaf("game-accessory","游戏配件","game"),leaf("game-physical","实体游戏","game"))),
    Group("digital","数码",listOf(leaf("digital-phone","手机平板","digital"),leaf("digital-computer","电脑配件","digital"),leaf("digital-audio","影音设备","digital"))),
    Group("study","学习用品",listOf(leaf("study-books","教材"),leaf("study-stationery","文具"),leaf("study-material","学习资料"))),
    Group("clothes","服饰箱包",listOf(leaf("clothes-daily","日常服装"),leaf("clothes-shoes","鞋靴"),leaf("clothes-bags","箱包"))),
    Group("home","生活家居",listOf(leaf("home-dorm","宿舍用品"),leaf("home-appliance","小家电"),leaf("home-furniture","家居用品"))),
    Group("sports","运动户外",listOf(leaf("sports-gear","运动装备"),leaf("sports-outdoor","户外用品"))),
    Group("other","其他",listOf(leaf("other-goods","其他闲置")))
)

internal fun Connection.upgradeCatalog() {
    change("""CREATE TABLE category_nodes(id TEXT PRIMARY KEY,parent TEXT NOT NULL DEFAULT '',name TEXT NOT NULL,
        sort INTEGER NOT NULL,active INTEGER NOT NULL DEFAULT 1,template TEXT NOT NULL DEFAULT '',UNIQUE(parent,name))""")
    change("ALTER TABLE goods ADD COLUMN category_id TEXT")
    change("ALTER TABLE goods ADD COLUMN attributes TEXT NOT NULL DEFAULT '{}'")
    change("CREATE INDEX goods_category_id ON goods(category_id)")
    groups.forEachIndexed { i,g ->
        change("INSERT INTO category_nodes(id,name,sort) VALUES(?,?,?)",g.id,g.label,i+1)
        g.children.forEachIndexed { j,(id,name,template) ->
            change("INSERT INTO category_nodes(id,parent,name,sort,template) VALUES(?,?,?,?,?)",id,g.id,name,j+1,template)
        }
        change("INSERT INTO category_nodes(id,parent,name,sort) VALUES(?,?,?,99)",g.id+"-unsorted",g.id,"未细分")
    }
    assignUncategorized()
    change("PRAGMA user_version=6")
}

internal fun legacyCategoryId(category:String,title:String):String {
    val t=title.lowercase()
    fun has(vararg words:String)=words.any(t::contains)
    return when {
        has("cos假发","cosplay假发","假发") -> "cosplay-wig"
        has("cos道具","cosplay道具","cos鞋") -> "cosplay-prop"
        has("cosplay","cos服","cos ply","cosplya") -> "cosplay-clothes"
        has("switch","playstation","xbox","游戏主机") && has("手柄","摇杆","配件","底座") -> "game-accessory"
        has("switch","playstation","xbox","游戏主机","ps5") && has("卡带","游戏盘","光盘") -> "game-physical"
        has("switch","playstation","xbox","游戏主机","ps5") -> "game-console"
        has("吧唧","徽章","立牌","动漫周边","手办") -> "acg-merch"
        category=="数码" && has("键盘","鼠标","电源","固态硬盘","主板","显卡","apple pencil") -> "digital-computer"
        category=="数码" && has("手机","平板","ipad","iphone") -> "digital-phone"
        category=="数码" && has("耳机","音箱","麦克风") -> "digital-audio"
        category=="教材" && has("教材","高等数学","教科书","课本") -> "study-books"
        category=="文具" && has("文具","笔袋","钢笔","圆珠笔","铅笔") -> "study-stationery"
        category=="服饰" && has("背包","书包","挎包") -> "clothes-bags"
        category=="服饰" && has("运动鞋","球鞋","靴") -> "clothes-shoes"
        category=="生活" && has("台灯","风扇","电水壶") -> "home-appliance"
        else -> (when(category) {
            "教材","文具","学习用品" -> "study"
            "生活","生活家居" -> "home"
            "运动","运动户外" -> "sports"
            "服饰","服饰箱包" -> "clothes"
            "数码" -> "digital"
            "游戏" -> "games"
            "动漫与 Cosplay" -> "acg"
            else -> "other"
        })+"-unsorted"
    }
}

internal fun Connection.assignUncategorized() {
    for (g in rows("SELECT id,title,category,work,role FROM goods WHERE category_id IS NULL")) {
        val id=legacyCategoryId(g["category"].toString(),g["title"].toString())
        val template=one("SELECT template FROM category_nodes WHERE id=?",id)["template"] as String
        val supported=fields(template).map {it.key}.toSet()
        val attributes=listOf("work","role").filter {it in supported && g[it]?.toString()?.isNotBlank()==true}
            .associateWith {listOf(g[it].toString())}
        change("UPDATE goods SET category_id=?,attributes=? WHERE id=?",id,catalogJson.toJson(attributes),g["id"])
    }
}

internal fun Connection.catalog(activeOnly:Boolean):List<Map<String,Any?>> {
    val where=if(activeOnly) "WHERE n.active=1 AND (n.parent='' OR p.active=1)" else ""
    return rows("""SELECT n.id,n.parent,n.name,n.sort,n.active,n.template,p.name AS parentName
        FROM category_nodes n LEFT JOIN category_nodes p ON p.id=n.parent $where ORDER BY n.sort,n.name""")
        .map {it + ("fields" to fields(it["template"] as String))}
}

internal fun Connection.chooseCategory(id:String):Map<String,Any?> =
    rows("""SELECT n.*,p.id AS root FROM category_nodes n JOIN category_nodes p ON p.id=n.parent
        WHERE n.id=? AND n.active=1 AND p.active=1""",id).firstOrNull() ?: fail(400,"请选择启用的二级分类")

internal fun catalogAttributes(template:String,body:JsonObject):Map<String,List<String>> {
    val raw=body.get("attributes") ?: return emptyMap()
    if(!raw.isJsonObject) fail(400,"商品属性格式无效")
    return fields(template).mapNotNull { f ->
        val field=raw.asJsonObject.get(f.key) ?: return@mapNotNull null
        if(!field.isJsonArray || field.asJsonArray.size()>12) fail(400,"请检查"+f.label)
        val values=field.asJsonArray.map {
            if(!it.isJsonPrimitive || !it.asJsonPrimitive.isString) fail(400,"请检查"+f.label)
            it.asString.trim()
        }.filter {it.isNotEmpty()}.distinct()
        val maxLength=if(f.key in listOf("work","role"))20 else 40
        if((!f.multiple && values.size>1) || values.any {it.length>maxLength || (f.options.isNotEmpty() && it !in f.options)})fail(400,"请检查"+f.label)
        if(values.isEmpty())null else f.key to values
    }.toMap()
}

internal fun legacyName(node:Map<String,Any?>):String = when(node["root"]) {
    "acg","clothes" -> "服饰"
    "games","digital" -> "数码"
    "study" -> if(node["id"]=="study-stationery") "文具" else "教材"
    "home" -> "生活"
    "sports" -> "运动"
    else -> "其他"
}

internal fun Connection.saveCatalogNode(body:JsonObject):String {
    val name=body.field("name",24)
    val sort=body.get("sort")?.asInt ?: 99
    val active=if(body.get("active")?.asInt==0)0 else 1
    val id=body.get("id")?.asString
    val old=id?.let {one("SELECT parent FROM category_nodes WHERE id=?",it)}
    val parent=old?.get("parent")?.toString() ?: body.get("parent")?.asString.orEmpty()
    if(parent.isNotEmpty() && rows("SELECT id FROM category_nodes WHERE id=? AND parent=''",parent).isEmpty())fail(400,"请选择一级分类")
    if(rows("SELECT id FROM category_nodes WHERE name=? AND parent=? AND id<>?",name,parent,id.orEmpty()).isNotEmpty())fail(409,"同级分类已存在")
    if(id==null) change("INSERT INTO category_nodes(id,parent,name,sort,active) VALUES(?,?,?,?,?)","custom-"+UUID.randomUUID(),parent,name,sort,active)
    else change("UPDATE category_nodes SET name=?,sort=?,active=? WHERE id=?",name,sort,active,id)
    return name
}

internal fun Connection.reclassifyGood(goods:Int,nodeId:String) {
    val node=chooseCategory(nodeId)
    val old=one("SELECT category_id, attributes FROM goods WHERE id=?",goods)
    if(old["category_id"]==nodeId)return
    val parsed=Gson().fromJson(old["attributes"].toString(),JsonObject::class.java)
    val keep=catalogAttributes(node["template"].toString(),JsonObject().apply {add("attributes",parsed)})
    change("UPDATE goods SET category_id=?,category=?,attributes=?,work=?,role=?,revision=revision+1 WHERE id=?",
        nodeId,legacyName(node),catalogJson.toJson(keep),keep["work"]?.firstOrNull().orEmpty(),keep["role"]?.firstOrNull().orEmpty(),goods)
}
