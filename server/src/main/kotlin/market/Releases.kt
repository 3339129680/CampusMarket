package market

import com.android.apksig.ApkVerifier
import com.android.apksig.apk.ApkUtils
import com.android.apksig.internal.apk.AndroidBinXmlParser
import com.android.apksig.util.DataSources
import com.google.gson.JsonObject
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.sql.Connection
import java.util.Base64
import java.util.HexFormat

internal data class ApkDownload(val bytes: ByteArray)

internal fun Connection.ensureReleases() {
    change("""CREATE TABLE IF NOT EXISTS app_releases(
        id INTEGER PRIMARY KEY, packageName TEXT NOT NULL, signer TEXT NOT NULL,
        versionCode INTEGER NOT NULL, versionName TEXT NOT NULL, notes TEXT NOT NULL,
        sha256 TEXT NOT NULL UNIQUE, size INTEGER NOT NULL, apk BLOB NOT NULL,
        mode TEXT NOT NULL CHECK(mode IN ('draft','optional','required','withdrawn')),
        updated INTEGER NOT NULL, UNIQUE(packageName,signer,versionCode))""")
    change("""CREATE UNIQUE INDEX IF NOT EXISTS one_app_release ON app_releases(packageName,signer)
        WHERE mode IN ('optional','required')""")
}

private const val columns = "id,packageName,signer,versionCode,versionName,notes,sha256,size,mode,updated"
private const val active = "mode IN ('optional','required')"
internal fun Connection.releaseList() = rows("SELECT $columns FROM app_releases ORDER BY versionCode DESC,id DESC")

// 登录前也能检查更新。服务器只提供已发布的同包名、同签名渠道，撤回立即停止下载。
internal fun Connection.updateRoute(e: MarketRequest, path: List<String>): Any {
    if (e.method != "GET") fail(405, "方法无效")
    e.respondHeader("Cache-Control", "no-store")
    if (path.size == 1) {
        val pkg = queryParam(e.query, "package")
        val signer = queryParam(e.query, "signer")
        if (pkg.isNullOrBlank() || signer == null || !Regex("[0-9a-f]{64}").matches(signer)) fail(400, "更新渠道无效")
        val release = rows("SELECT $columns FROM app_releases WHERE packageName=? AND signer=? AND $active", pkg, signer).firstOrNull()
        return if (release == null) mapOf("available" to false) else mapOf("available" to true, "release" to release)
    }
    if (path.size != 2 || !Regex("[0-9a-f]{64}\\.apk").matches(path[1])) fail(404, "安装包不存在")
    val data = one("SELECT apk FROM app_releases WHERE sha256=? AND $active", path[1].removeSuffix(".apk"))
    e.respondHeader("Content-Disposition", "attachment; filename=CampusMarket.apk")
    return ApkDownload(data["apk"] as ByteArray)
}

private fun sha(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

private data class Apk(val pkg: String, val signer: String, val code: Int, val name: String)
private fun inspect(bytes: ByteArray): Apk {
    try {
        val source = DataSources.asDataSource(ByteBuffer.wrap(bytes))
        val result = ApkVerifier.Builder(source).build().verify()
        if (!result.isVerified || result.signerCertificates.size != 1) fail(400, "APK 签名无效或签名者不唯一")
        val manifest = ApkUtils.getAndroidManifest(source)
        val pkg = ApkUtils.getPackageNameFromBinaryAndroidManifest(manifest.duplicate())
        val code = ApkUtils.getVersionCodeFromBinaryAndroidManifest(manifest.duplicate())
        if (code <= 0 || ApkUtils.getMinSdkVersionFromBinaryAndroidManifest(manifest.duplicate()) > 26)
            fail(400, "请使用兼容 Android 8.0 的正式版本号")
        val xml = AndroidBinXmlParser(manifest)
        while (xml.next() != AndroidBinXmlParser.EVENT_END_DOCUMENT) {
            if (xml.eventType != AndroidBinXmlParser.EVENT_START_ELEMENT || xml.name != "manifest") continue
            val index = (0 until xml.attributeCount).first { xml.getAttributeName(it) == "versionName" }
            val name = xml.getAttributeStringValue(index)
            if (name.isBlank() || name.length > 64) fail(400, "版本名称无效")
            return Apk(pkg, sha(result.signerCertificates.single().encoded), code, name)
        }
    } catch (problem: Problem) {
        throw problem
    } catch (_: Exception) {
        fail(400, "无法验证安装包，请上传已签名的完整 APK")
    }
    fail(400, "安装包缺少版本信息")
}

internal fun Connection.manageRelease(b: JsonObject, actor: String, online: Boolean): Any {
    val action = b.field("action")
    val now = System.currentTimeMillis()
    if (action == "upload") {
        val notes = b.field("notes", 800)
        val bytes = try { Base64.getDecoder().decode(b.field("apk", 14_000_000)) }
            catch (_: IllegalArgumentException) { fail(400, "安装包格式无效") }
        if (bytes.size !in 1..10_485_760) fail(413, "APK 不能超过 10 MB")
        val apk = inspect(bytes)
        val expected = if (online) "edu.campus.market.online" else "edu.campus.market"
        if (apk.pkg != expected) fail(400, "请上传包名为 $expected 的安装包")
        val inserted = change("""INSERT OR IGNORE INTO app_releases
            (packageName,signer,versionCode,versionName,notes,sha256,size,apk,mode,updated)
            VALUES (?,?,?,?,?,?,?,?,'draft',?)""", apk.pkg, apk.signer, apk.code, apk.name, notes, sha(bytes), bytes.size, bytes, now)
        if (inserted != 1) fail(409, "此版本已存在，请递增 versionCode 后重新构建")
        audit(actor,"release",apk.code.toString(),action,"上传草稿 "+apk.name)
        return mapOf("ok" to true)
    }
    val id = b.field("id").toIntOrNull() ?: fail(400, "版本编号无效")
    val row = one("SELECT $columns FROM app_releases WHERE id=?", id)
    if (row["mode"] != b.field("previous")) fail(409, "发布状态已变更，请刷新后重试")
    val reason = when (action) {
        "optional", "required" -> {
            if (action == "required" && b.get("confirm")?.asString != row["versionCode"].toString())
                fail(400, "请输入正确的版本号以确认强制更新")
            val current = rows("SELECT versionCode FROM app_releases WHERE packageName=? AND signer=? AND $active",
                row["packageName"],row["signer"]).firstOrNull()
            if (current != null && (current["versionCode"] as Int) > (row["versionCode"] as Int))
                fail(409, "已有更高版本在推送，请先撤回")
            change("UPDATE app_releases SET mode='withdrawn',updated=? WHERE packageName=? AND signer=? AND $active",
                now,row["packageName"],row["signer"])
            if (action == "required") "强制更新" else "普通更新"
        }
        "withdrawn" -> {
            if (row["mode"] !in listOf("optional","required")) fail(409, "该版本未在推送")
            "撤回更新"
        }
        else -> fail(400,"操作无效")
    }
    change("UPDATE app_releases SET mode=?,updated=? WHERE id=?", action, now, id)
    audit(actor,"release",row["versionCode"].toString(),action,reason+" "+row["versionName"])
    return mapOf("ok" to true)
}
