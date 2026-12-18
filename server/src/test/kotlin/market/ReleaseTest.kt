package market

import com.google.gson.JsonObject
import java.sql.DriverManager
import org.junit.Assert.*
import org.junit.Test

class ReleaseTest {
    @Test fun publicationRequiresConfirmationAndProtectsDrafts() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            db.prepareStore(":memory:", true)
            val hash = "a".repeat(64)
            val cert = "b".repeat(64)
            val request = MarketRequest("/updates", "package=market&signer=$cert", "GET", 8787,
                "127.0.0.1", true, { null }, { _, _ -> })
            fun available(req: MarketRequest = request) =
                (db.updateRoute(req, listOf("updates")) as Map<*, *>)["available"]
            fun download() = db.updateRoute(request, listOf("updates", "$hash.apk")) as ApkDownload
            fun publish(from: String, to: String, code: String = "") =
                db.manageRelease(JsonObject().apply {
                    addProperty("id", 1)
                    addProperty("previous", from)
                    addProperty("action", to)
                    addProperty("confirm", code)
                }, "test", true)

            db.change("""INSERT INTO app_releases VALUES(1,'market',?,5,'2.3','修复问题',?,2,?,'draft',1)""",
                cert, hash, byteArrayOf(1,2))
            assertEquals(false, available())
            assertThrows(Problem::class.java) { download() }
            publish("draft", "optional")
            assertEquals(true, available())
            assertFalse(db.releaseList().single().containsKey("apk"))
            assertArrayEquals(byteArrayOf(1,2), download().bytes)
            val other = MarketRequest("/updates", "package=market&signer=$hash", "GET", 8787,
                "127.0.0.1", true, { null }, { _, _ -> })
            assertEquals(false, available(other))
            assertThrows(Problem::class.java) { publish("optional", "required", "4") }
            assertThrows(Problem::class.java) { publish("draft", "required", "5") }
            publish("optional", "required", "5")
            assertEquals("required", db.releaseList().single()["mode"])
            publish("required", "withdrawn")
            assertEquals(false, available())
            assertThrows(Problem::class.java) { download() }
        }
    }
}
