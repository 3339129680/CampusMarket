package market

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.*
import io.ktor.server.application.hooks.CallSetup
import io.ktor.server.application.hooks.ResponseSent
import io.ktor.server.cio.CIO
import io.ktor.server.engine.*
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray
import java.net.URI
import java.sql.DriverManager

internal class MarketRequest(
    val path: String,
    val query: String?,
    val method: String,
    val port: Int,
    val clientIp: String,
    val online: Boolean,
    val header: (String) -> String?,
    val respondHeader: (String, String) -> Unit
)

private const val maxBody = 16_500_000
private val gson = Gson()
private val proxyIp = Regex("[0-9a-fA-F:.]{3,45}")
private val appRoutes = setOf(
    "health", "updates", "login", "register", "logout", "profile", "users", "orders",
    "meetings", "inbox", "mine", "favorites", "goods", "categories"
)
private val adminRoutes = setOf("admin", "manage")

private suspend fun ApplicationCall.jsonBody(): JsonObject {
    val declared = request.header("Content-Length")?.toLongOrNull()
    if (declared != null && declared > maxBody) fail(413, "上传内容过大")
    val bytes = receiveChannel().readRemaining(maxBody.toLong() + 1).readByteArray()
    if (bytes.size > maxBody) fail(413, "上传内容过大")
    if (bytes.isEmpty()) return JsonObject()
    return JsonParser.parseString(bytes.toString(Charsets.UTF_8)).asJsonObject
}

internal fun launchMarket(args: Array<String>) {
    val file = args.getOrNull(0) ?: "campus.db"
    val port = args.getOrNull(1)?.toInt() ?: 8787
    val threads = (args.getOrNull(2)?.toIntOrNull() ?: 6).coerceIn(1, 32)
    val adminPort = args.getOrNull(3)?.toInt()
    require(port in 1..65535 && (adminPort == null || (adminPort in 1..65535 && adminPort != port))) {
        "应用端口和管理端口必须有效且互不相同"
    }
    val online = adminPort != null
    val provider = args.getOrNull(4) ?: "cloudflare"
    require(provider in setOf("cloudflare", "localhostrun")) { "不支持的 HTTPS 隧道" }
    val logging = online || System.getenv("MARKET_LOG") == "1" || System.getProperty("market.log") == "1"
    val storage = Dispatchers.IO.limitedParallelism(threads)

    DriverManager.getConnection("jdbc:sqlite:$file").use { db ->
        db.tune()
        db.prepareStore(file, online)
        db.purgeSessions()
        db.commit()
        val market = Market(db)
        val server = embeddedServer(CIO, configure = {
            for (listener in listOfNotNull(port, adminPort)) connector {
                host = "127.0.0.1"
                this.port = listener
            }
        }) {
            install(StatusPages) {
                exception<Exception> { call, error ->
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    val problem = error as? Problem
                    val code = problem?.status ?: when (error) {
                        is JsonParseException, is IllegalStateException, is IllegalArgumentException -> 400
                        else -> 500
                    }
                    if (code >= 500) System.err.println("CampusMarket request failed: ${error.javaClass.simpleName}")
                    val message = problem?.message ?: if (code == 400) "请求格式无效" else "服务端处理失败"
                    call.respondText(
                        gson.toJson(mapOf("error" to message, "code" to (problem?.code ?: statusCode(code)))),
                        ContentType.Application.Json,
                        HttpStatusCode.fromValue(code)
                    )
                }
            }
            if (logging) monitor.subscribe(ApplicationStarted) {
                println("CampusMarket API: http://127.0.0.1:$port")
                if (adminPort != null) println("CampusMarket local admin: http://127.0.0.1:$adminPort/admin")
            }
            if (logging) install(MarketMetrics)
            intercept(ApplicationCallPipeline.Setup) {
                call.response.headers.append("X-Content-Type-Options", "nosniff")
            }
            routing {
                route("{path...}") {
                    handle {
                        val uri = URI(call.request.uri)
                        val first = uri.path.trim('/').substringBefore('/')
                        val localPort = call.request.local.localPort
                        val publicConnector = online && localPort == port
                        if ((publicConnector && first !in appRoutes) ||
                            (online && !publicConnector && first !in adminRoutes)) fail(404, "接口不存在")

                        // Both tunnel clients connect to the dedicated loopback listener.
                        val clientIp = if (publicConnector && call.request.local.remoteAddress == "127.0.0.1") {
                            val ip = when (provider) {
                                "localhostrun" -> call.request.header("X-Forwarded-For")?.substringAfterLast(',')?.trim()
                                else -> call.request.header("CF-Connecting-IP")
                            }
                            ip?.takeIf(proxyIp::matches)
                        } else null
                        val protocol = call.request.header("X-Forwarded-Proto")?.substringAfterLast(',')?.trim()
                        if (clientIp != null && protocol != "https") fail(403, "请通过 HTTPS 访问")
                        val input = MarketRequest(
                            uri.path, uri.rawQuery, call.request.httpMethod.value, localPort,
                            clientIp ?: call.request.local.remoteAddress, online,
                            { name -> call.request.header(name) },
                            { name, value -> call.response.headers.append(name, value) }
                        )
                        val asset = if (first == "admin") adminAsset(input) else null
                        if (asset != null) {
                            call.respondBytes(asset.data, ContentType.parse(asset.contentType))
                        } else {
                            val body = call.jsonBody()
                            when (val response = withContext(storage) { market.handle(input, body) }) {
                                is ApkDownload -> call.respondBytes(response.bytes, ContentType.parse("application/vnd.android.package-archive"))
                                is ByteArray -> call.respondBytes(response, ContentType.Image.JPEG)
                                else -> call.respondText(gson.toJson(response), ContentType.Application.Json)
                            }
                        }
                    }
                }
            }
        }
        server.start(wait = true)
    }
}

private val requestStart = io.ktor.util.AttributeKey<Long>("market-request-start")
private val MarketMetrics = createApplicationPlugin("MarketMetrics") {
    on(CallSetup) { call -> call.attributes.put(requestStart, System.nanoTime()) }
    on(ResponseSent) { call ->
        val start = call.attributes.getOrNull(requestStart) ?: return@on
        val elapsed = (System.nanoTime() - start) / 1_000_000
        println("[req] ${call.request.httpMethod.value} ${call.response.status()?.value ?: 200} ${elapsed}ms")
    }
}
