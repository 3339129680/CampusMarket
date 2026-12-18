package edu.campus.market

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.Window
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.FileProvider
import okhttp3.Call
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors

/** 同一进程只保留一个前台弹窗。检查不依赖登录，也不向安装包接口发送登录凭据。 */
internal object AppUpdates {
    private val main = Handler(Looper.getMainLooper())
    private val workers = Executors.newFixedThreadPool(2)
    private val client = Api.client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private const val interval = 60_000L
    private var screen: Screen? = null
    private var dialog: Dialog? = null
    private var current: Release? = null
    private var checkedAt = -interval
    private var checking = false
    private var manual = false
    private var restored = false
    private var download: Call? = null
    private var ready: File? = null
    private var progress = 0
    private var message = ""
    private val poll = Runnable { checkNow() }

    private fun prefs(context: Context) = context.getSharedPreferences("app_updates", Context.MODE_PRIVATE)

    fun resume(page: Screen) {
        if (page.isFinishing) return
        screen = page
        if (!restored) {
            restored = true
            // 已确认的强制更新跨进程生效；收到撤回、降为普通或升级成功时清除。
            val saved = prefs(page).getString("required", null)
            current = runCatching {
                gson.fromJson(saved, Release::class.java)?.takeIf {
                    it.required && it.versionCode > BuildConfig.VERSION_CODE &&
                        it.matches(page.packageName, installedSigner(page))
                }
            }.getOrNull()
        }
        present()
        val elapsed = SystemClock.elapsedRealtime() - checkedAt
        main.removeCallbacks(poll)
        if (elapsed >= interval || (current?.required == true && elapsed >= 5000)) checkNow()
        else if (!checking) main.postDelayed(poll, interval - elapsed)
    }

    fun pause(page: Screen) {
        if (screen !== page) return
        screen = null
        main.removeCallbacks(poll)
        dismiss()
    }

    fun checkManually(page: Screen) {
        if (page !== screen || manual) return
        manual = true
        page.toast("正在检查更新…")
        checkNow()
    }

    private fun checkNow() {
        val app = screen?.applicationContext ?: return
        if (checking) return
        checking = true
        main.removeCallbacks(poll)
        workers.execute {
            val result = runCatching {
                val cert = installedSigner(app)
                val path = "/updates?package=" + app.packageName + "&signer=" + cert
                client.newCall(Api.request(path, "", null)).execute().use { response ->
                    val reply = Api.decode(response.code(), response.body()!!.string(), false).asJsonObject
                    require(reply["available"].asJsonPrimitive.isBoolean)
                    if (!reply["available"].asBoolean) null else {
                        val release = gson.fromJson(reply["release"], Release::class.java)
                        require(release.matches(app.packageName, cert))
                        release.takeIf { it.versionCode > BuildConfig.VERSION_CODE }
                    }
                }
            }
            main.post {
                checkedAt = SystemClock.elapsedRealtime()
                checking = false
                val requested = manual
                manual = false
                if (result.isSuccess) {
                    val next = result.getOrNull()
                    if (current != next) {
                        dismiss()
                        cancelDownload()
                        current = next
                        ready = null
                        message = ""
                    }
                    val store = prefs(app)
                    val saved = next?.takeIf { it.required }?.let { gson.toJson(it) }
                    if (store.getString("required", null) != saved)
                        store.edit().putString("required", saved).apply()
                    if (requested && next == null) screen?.toast("已是最新版本")
                    present(requested)
                } else if (requested) {
                    screen?.toast("检查失败，请检查网络后重试")
                }
                if (screen != null) main.postDelayed(poll, interval)
            }
        }
    }

    private fun present(requested: Boolean = false) {
        val page = screen ?: return
        val release = current ?: return
        if (page.isFinishing || page.isDestroyed || dialog != null) return
        // 普通提醒不打断发布、聊天和结算。
        if (!release.required && page !is Home && page !is Profile && page !is Login) return
        if (!release.shouldPrompt(BuildConfig.VERSION_CODE, prefs(page).getString("skip", null), requested)) return
        val modal = Dialog(page)
        modal.requestWindowFeature(Window.FEATURE_NO_TITLE)
        modal.setContentView(R.layout.app_update)
        modal.setCancelable(!release.required)
        modal.setCanceledOnTouchOutside(!release.required)
        modal.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(.42f)
        }
        modal.findViewById<TextView>(R.id.updateTitle).text =
            if (release.required) "需要更新校园集市" else "校园集市有新版本"
        val mb = String.format(Locale.ROOT, "%.1f", release.size / 1048576.0)
        modal.findViewById<TextView>(R.id.updateVersion).text =
            "v${BuildConfig.VERSION_NAME}  →  v${release.versionName}   ·   $mb MB"
        modal.findViewById<TextView>(R.id.updateNotes).text = release.notes
        fun skip() {
            prefs(page).edit().putString("skip", release.sha256).apply()
            cancelDownload()
            dismiss()
        }
        modal.setOnCancelListener { if (!release.required && dialog === modal) skip() }
        modal.findViewById<Button>(R.id.updateLater).apply {
            text = if (release.required) "退出应用" else "暂不更新"
            setOnClickListener {
                if (release.required) {
                    cancelDownload()
                    page.finishAffinity()
                } else skip()
            }
        }
        modal.findViewById<Button>(R.id.updateNow).setOnClickListener {
            // 手动重新选择安装后，从系统授权界面回来仍应显示继续安装。
            prefs(page).edit().remove("skip").apply()
            if (ready != null) install(page) else startDownload(page.applicationContext, release)
        }
        dialog = modal
        render()
        modal.show()
        modal.window?.setLayout(minOf(page.dp(370), page.resources.displayMetrics.widthPixels - page.dp(36)), -2)
    }

    private fun render() {
        val modal = dialog ?: return
        val required = current?.required == true
        modal.findViewById<ProgressBar>(R.id.updateProgress).apply {
            visibility = if (download != null) View.VISIBLE else View.GONE
            progress = AppUpdates.progress
        }
        modal.findViewById<TextView>(R.id.updateHint).text = when {
            message.isNotEmpty() -> message
            required -> "当前版本已停止支持，更新后才能继续使用。"
            else -> "也可以稍后在「我的」中检查更新。"
        }
        modal.findViewById<Button>(R.id.updateNow).apply {
            isEnabled = download == null
            text = when {
                download != null -> "正在下载 $progress%"
                ready != null -> "继续安装"
                message.isNotEmpty() -> "重试下载"
                else -> "立即更新"
            }
        }
    }

    private fun dismiss() {
        dialog?.dismiss()
        dialog = null
    }

    private fun cancelDownload() {
        download?.cancel()
        download = null
    }

    private fun startDownload(app: Context, release: Release) {
        if (download != null) return
        val call = client.newCall(Api.request("/updates/${release.sha256}.apk", "", null))
        download = call
        progress = 0
        message = ""
        render()
        workers.execute {
            val result = runCatching {
                val dir = File(app.cacheDir, "updates").apply { mkdirs() }
                val temp = File.createTempFile("campus-", ".apk", dir)
                try {
                    val hash = MessageDigest.getInstance("SHA-256")
                    var received = 0L
                    var last = 0
                    call.execute().use { response ->
                        require(response.isSuccessful)
                        response.body()!!.byteStream().use { input ->
                            temp.outputStream().use { output ->
                                val buffer = ByteArray(32768)
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    received += count
                                    require(received <= release.size)
                                    hash.update(buffer, 0, count)
                                    output.write(buffer, 0, count)
                                    val percent = (received * 100 / release.size).toInt()
                                    if (percent > last) {
                                        last = percent
                                        main.post { if (download === call) { progress = percent; render() } }
                                    }
                                }
                            }
                        }
                    }
                    require(received == release.size && hex(hash.digest()) == release.sha256)
                    verifyArchive(app, temp, release)
                    val target = File(dir, "campus-${release.sha256}.apk")
                    require(!call.isCanceled() && temp.renameTo(target))
                    dir.listFiles()?.filter { it != target && it.name.startsWith("campus-") && it.name.length == target.name.length }
                        ?.forEach { it.delete() }
                    target
                } finally {
                    temp.delete()
                }
            }
            main.post {
                if (download !== call) return@post
                download = null
                ready = result.getOrNull()
                if (ready == null) {
                    message = "安装包下载或校验失败，请重试。"
                    checkNow()
                } else if (dialog != null) screen?.let { install(it) }
                render()
            }
        }
    }

    private fun install(page: Screen) {
        val file = ready ?: return
        if (!file.isFile) {
            ready = null
            message = "安装包已清理，请重新下载。"
        } else try {
            if (!page.packageManager.canRequestPackageInstalls()) {
                message = "允许校园集市安装应用后，请返回并点「继续安装」。"
                page.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + page.packageName)))
            } else {
                val uri = FileProvider.getUriForFile(page, page.packageName + ".updates", file)
                message = "请在系统安装界面确认更新。"
                page.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        } catch (_: Exception) {
            message = "无法打开系统安装程序，请检查安装权限。"
        }
        render()
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    @Suppress("DEPRECATION")
    private fun signer(info: PackageInfo) = hex(MessageDigest.getInstance("SHA-256")
        .digest(requireNotNull(info.signatures?.singleOrNull()).toByteArray()))
    @Suppress("DEPRECATION")
    private fun installedSigner(app: Context) =
        signer(app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SIGNATURES))

    @Suppress("DEPRECATION")
    private fun verifyArchive(app: Context, file: File, release: Release) {
        val info = requireNotNull(app.packageManager.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES))
        require(info.packageName == app.packageName && info.versionCode == release.versionCode &&
            info.versionName == release.versionName && signer(info) == installedSigner(app))
    }
}
