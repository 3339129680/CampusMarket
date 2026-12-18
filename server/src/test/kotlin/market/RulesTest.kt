package market

import com.google.gson.JsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.sql.DriverManager
import java.sql.SQLException

class RulesTest {
    private fun body(vararg pairs: Pair<String, Any>) = JsonObject().apply {
        pairs.forEach { (key, value) -> addProperty(key, value as String) }
    }

    @Test fun fieldTrimsAndRejectsBlankOrOverlong() {
        val json = body("name" to "  张三  ", "blank" to "   ", "long" to "x".repeat(21))
        assertEquals("张三", json.field("name"))
        assertThrows(Problem::class.java) { json.field("blank") }
        assertThrows(Problem::class.java) { json.field("missing") }
        assertThrows(Problem::class.java) { json.field("long", 20) }
        assertEquals(400, assertThrows(Problem::class.java) { json.field("missing") }.status)
    }

    @Test fun centsAcceptsOneToOneHundredMillion() {
        assertEquals(1, body("price" to "1").cents())
        assertEquals(99999999, body("price" to "99999999").cents())
        for (bad in listOf("0", "-1", "abc", "100000000", "")) {
            assertEquals(400, assertThrows(Problem::class.java) { body("price" to bad).cents() }.status)
        }
    }

    @Test fun digestIsSaltedAndStable() {
        val first = digest("Campus123", "salt-a")
        val second = digest("Campus123", "salt-a")
        val other = digest("Campus123", "salt-b")
        assertEquals(32, first.size)
        assertArrayEquals(first, second)
        assertNotEquals(first.toList(), other.toList())
    }

    @Test fun prepareStoreSeedsOnceAndIsIdempotent() {
        val file = File.createTempFile("campus-rules", ".db").apply { delete() }
        try {
            DriverManager.getConnection("jdbc:sqlite:" + file.absolutePath).use { db ->
                db.prepareStore(file.absolutePath)
                fun count(sql: String) = (db.one(sql)["c"] as Number).toInt()
                assertEquals(4, count("SELECT count(*) AS c FROM goods"))
                assertEquals(1, count("SELECT count(*) AS c FROM store_identity"))
                assertEquals(6, (db.one("PRAGMA user_version")["user_version"] as Number).toInt())

                assertEquals(4, count("SELECT count(*) AS c FROM goods WHERE category_id IS NOT NULL"))

                db.prepareStore(file.absolutePath)
                assertEquals(4, count("SELECT count(*) AS c FROM goods"))
                assertEquals(1, count("SELECT count(*) AS c FROM store_identity"))
            }
        } finally {
            listOf("", "-wal", "-shm").forEach { File(file.absolutePath + it).delete() }
        }
    }

    @Test fun newAccountUsesDefaultUntilItUploadsItsOwnAvatar() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            db.prepareStore(":memory:", online = true)
            db.autoCommit = false
            val market = Market(db)
            fun request(path: String, token: String = "", data: JsonObject? = null): Any {
                val req = MarketRequest(path, null, if (data == null) "GET" else "POST",
                    8787, "127.0.0.1", true, { "Bearer $token" }, { _, _ -> })
                return market.handle(req, data ?: JsonObject())
            }
            fun register(name: String) = (request("/register", data = body(
                "name" to name, "password" to "demo1234")) as Map<*, *>)["token"].toString()
            val first = register("newbie")
            val other = register("classmate")
            fun hasAvatar(path: String, token: String) = (request(path, token) as Map<*, *>)["hasAvatar"]
            assertEquals(false, hasAvatar("/profile", first))
            assertEquals(false, hasAvatar("/users/newbie", other))
            val photo = demoPhoto(0)
            request("/profile", first, body("avatar" to java.util.Base64.getEncoder().encodeToString(photo)))
            assertEquals(true, hasAvatar("/users/newbie", other))
            assertArrayEquals(photo, request("/users/newbie/avatar", other) as ByteArray)
            assertEquals(false, hasAvatar("/profile", other))
        }
    }

    @Test fun profileConnectionsMatchCountsAndExposeOnlyPublicIdentity() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            db.prepareStore(":memory:")
            val request = MarketRequest("/users/seller/followers", null, "GET", 8787, "127.0.0.1", false, { null }, { _, _ -> })
            fun people(kind: String, name: String = "seller", req: MarketRequest = request) =
                db.userRoute(req, listOf("users", name, kind), "buyer") as Map<*, *>
            db.toggleFollow("buyer", "seller")
            assertEquals(1, db.countFollowers("seller"))
            assertEquals(0, db.countFollowing("seller"))
            val fan = (people("followers")["items"] as List<*>).single() as Map<*, *>
            assertEquals(setOf("name", "nickname"), fan.keys)
            assertEquals("buyer", fan["name"])
            assertEquals(emptyList<Any>(), people("following")["items"])
            assertEquals("seller", ((people("following", "buyer")["items"] as List<*>).single() as Map<*, *>)["name"])
            db.change("UPDATE users SET disabled=1 WHERE name='buyer'")
            assertEquals(0, db.countFollowers("seller"))
            assertEquals(emptyList<Any>(), people("followers")["items"])
            for (n in 1..41) {
                db.change("INSERT INTO users(name,salt,hash) VALUES(?, 'test', X'00')", "fan$n")
                db.change("INSERT INTO follows VALUES(?, 'seller', ?)", "fan$n", n)
            }
            val first = people("followers")
            assertEquals(true, first["more"])
            assertEquals(40, (first["items"] as List<*>).size)
            val next = MarketRequest(request.path, "offset=40", "GET", 8787, "127.0.0.1", false, { null }, { _, _ -> })
            val last = people("followers", req = next)
            assertEquals(false, last["more"])
            assertEquals("fan1", ((last["items"] as List<*>).single() as Map<*, *>)["name"])
        }
    }

    @Test fun publishedCountTracksPaymentWithoutLosingOrderHistory() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            db.prepareStore(":memory:")
            val item = db.one(listing + " WHERE owner='seller' ORDER BY id LIMIT 1")
            val id = item["id"]
            fun count() = (db.profilePayload("seller","seller")["listings"] as Number).toInt()
            val initial = count()
            fun checkState(expected: Int, archived: Int, sold: Int) {
                assertEquals(expected, count())
                val current = db.one(listing + " WHERE id=?", id)
                assertEquals(archived, current["offMarket"])
                assertEquals(sold, current["sold"])
                val feed = db.browse("buyer", item["title"].toString(), "", "", "", 0, 20)
                assertEquals(1 - archived, feed["total"])
            }
            val order = db.createOrder("buyer", item)
            val request = MarketRequest("/orders", null, "POST", 8787, "127.0.0.1", false, { null }, { _, _ -> })
            fun step(action: String, actor: String) {
                db.orderRoute(request, listOf("orders", order["id"].toString(), action), JsonObject(), actor, true)
            }
            checkState(initial, 0, 0)
            step("pay", "buyer")
            checkState(initial - 1, 1, 0)
            step("ship", "seller")
            checkState(initial - 1, 1, 0)
            step("confirm", "buyer")
            checkState(initial - 1, 1, 1)
            val other = db.one(listing + " WHERE owner='seller' AND $listed LIMIT 1")["id"]
            db.change("UPDATE goods SET hidden=1 WHERE id=?", other)
            assertEquals(initial - 2, count())
            db.change("UPDATE goods SET hidden=0,status='已售' WHERE id=?", other)
            assertEquals(initial - 2, count())
        }
    }

    @Test fun adminPasswordMinimumAppliesToSetupCreateChangeAndReset() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            db.prepareStore(":memory:")
            val headers = mutableMapOf("Host" to "127.0.0.1:8787", "Origin" to "http://127.0.0.1:8787",
                "X-Market-Client" to "console")
            fun post(action: String, data: JsonObject): Any {
                val request = MarketRequest("/manage/$action", null, "POST", 8787, "127.0.0.1", true,
                    { headers[it] }, { key, value -> if (key == "Set-Cookie") headers["Cookie"] = value.substringBefore(';') })
                return db.adminRoute(request, listOf(action), data)
            }
            fun tooShort(call: () -> Unit) = assertEquals(400, assertThrows(Problem::class.java) { call() }.status)
            fun setup(pass: String) = post("setup", body("name" to "tester", "password" to pass))
            tooShort { setup("abcde") }
            headers["X-CSRF-Token"] = (setup("Abcdef") as Map<*, *>)["csrf"].toString()
            fun change(pass: String) = post("password", body("oldPassword" to "Abcdef", "newPassword" to pass))
            tooShort { change("12345") }
            change("678901")
            fun manage(mode: String, pass: String) = post("admin", body("name" to "other",
                "action" to mode, "password" to pass, "role" to "read"))
            tooShort { manage("create", "a1234") }
            manage("create", "a1234Z")
            tooShort { manage("reset", "abcde") }
            manage("reset", "Xyzabc")
            post("login", body("name" to "other", "password" to "Xyzabc"))
            post("login", body("name" to "tester", "password" to "678901"))
        }
    }

    @Test fun adminThumbnailsRequireLoginAndDemoImportIsLocalOnly() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            db.prepareStore(":memory:")
            val item = db.one("SELECT id FROM goods ORDER BY id LIMIT 1")
            var cookie = ""
            fun request(action: String, online: Boolean = false) = MarketRequest(
                "/manage/$action", "id=" + item["id"], "GET", 8787, "127.0.0.1", online,
                { when (it) { "Host" -> "127.0.0.1:8787"; "Cookie" -> cookie; else -> null } },
                { _, _ -> }
            )
            fun read(action: String, online: Boolean = false) =
                db.adminRoute(request(action, online), listOf(action), JsonObject())
            assertEquals(401, assertThrows(Problem::class.java) { read("thumbnail") }.status)
            db.change("INSERT INTO admins(name,salt,hash,role) VALUES('tester','test',X'00','write')")
            db.change("INSERT INTO admin_sessions(key,csrf,expires,admin) VALUES('session','csrf',?,'tester')",
                System.currentTimeMillis() + 60000)
            cookie = "market_admin=session"
            assertArrayEquals(cardThumbnail(db.imageAt((item["id"] as Number).toInt(), 0)), read("thumbnail") as ByteArray)
            fun canSeed(online: Boolean) = (read("data", online) as Map<*, *>)["canSeed"]
            assertEquals(true, canSeed(false))
            assertEquals(false, canSeed(true))
            db.change("UPDATE admins SET role='read' WHERE name='tester'")
            assertEquals(false, canSeed(false))
        }
    }

    @Test fun onlyOneActiveReservationPerGoods() {
        val file = File.createTempFile("campus-rules", ".db").apply { delete() }
        try {
            DriverManager.getConnection("jdbc:sqlite:" + file.absolutePath).use { db ->
                db.prepareStore(file.absolutePath)
                fun reserve(buyer: String) = db.change(
                    "INSERT INTO meetings(goods,buyer,place,at,state) VALUES(1,?,'图书馆',0,'已预约')", buyer)
                assertEquals(1, reserve("buyer"))
                assertThrows(SQLException::class.java) { reserve("visitor") }
            }
        } finally {
            listOf("", "-wal", "-shm").forEach { File(file.absolutePath + it).delete() }
        }
    }
}
