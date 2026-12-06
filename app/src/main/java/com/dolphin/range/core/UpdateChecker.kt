package com.dolphin.range.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest

/**
 * 手动「检查更新」。
 *
 * 只有用户点按钮时才会联网，读仓库里的静态 JSON，不上传任何车辆或使用数据。
 * 每次发版：APK 传到 GitHub Release，再更新仓库里的 release/site/update.json。
 *
 * 车机网络环境复杂（raw.githubusercontent.com 常被墙或很慢），
 * 所以清单和 APK 都准备了几个备用地址，前一个失败自动换下一个。
 */
object UpdateChecker {

    private const val RAW_MANIFEST =
        "https://raw.githubusercontent.com/ChinaSyy/DolphinRange/main/release/site/update.json"

    /**
     * 更新清单地址，按顺序尝试。
     *
     * 1. GitHub raw（最新，但国内常连不上）
     * 2. ghfast.top 代理（国内可用，实时回源）
     * 3. gh-proxy.com 代理
     * 4. jsDelivr（有缓存，最后才用）
     */
    val MANIFEST_URLS: List<String> = listOf(
        RAW_MANIFEST,
        "https://ghfast.top/$RAW_MANIFEST",
        "https://gh-proxy.com/$RAW_MANIFEST",
        "https://cdn.jsdelivr.net/gh/ChinaSyy/DolphinRange@main/release/site/update.json"
    )

    /** 主地址，保留给旧代码/文档引用。 */
    const val MANIFEST_URL = RAW_MANIFEST

    /** APK 下载的备用代理前缀，按顺序尝试。 */
    private val APK_PROXIES = listOf(
        "https://ghfast.top/",
        "https://gh-proxy.com/"
    )

    data class UpdateInfo(
        val versionCode: Int,
        val versionName: String,
        val apkUrl: String,
        val sha256: String,
        val sizeBytes: Long,
        val notes: String
    )

    fun currentVersionCode(context: Context): Int = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        PackageInfoCompat.getLongVersionCode(info).toInt()
    }.getOrDefault(0)

    fun currentVersionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    }.getOrDefault("?")

    /**
     * 依次尝试各个清单地址，返回第一个能解析成功的结果。
     * 全部失败时抛出的异常里带「所有地址都连不上」之类的说明，方便用户判断是不是没网。
     */
    suspend fun fetch(urls: List<String> = MANIFEST_URLS): Result<UpdateInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                var lastError: Throwable? = null
                for (url in urls) {
                    if (!isAllowedUrl(url)) continue
                    try {
                        val body = httpGet(url)
                        return@runCatching parse(body)
                    } catch (t: Throwable) {
                        lastError = t
                    }
                }
                throw lastError ?: IllegalStateException("没有可用的更新地址")
            }.recoverCatching { t ->
                throw IllegalStateException(describe(t), t)
            }
        }

    /** 兼容只传一个地址的调用。 */
    suspend fun fetch(url: String): Result<UpdateInfo> = fetch(listOf(url))

    suspend fun download(
        context: Context,
        info: UpdateInfo,
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(isAllowedUrl(info.apkUrl)) { "下载地址必须是 https" }
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val target = File(dir, "DolphinRange-${info.versionName}.apk")
            if (target.exists()) target.delete()

            var lastError: Throwable? = null
            for (candidate in candidateApkUrls(info.apkUrl)) {
                try {
                    downloadFrom(candidate, target, info, onProgress)
                    lastError = null
                    break
                } catch (t: Throwable) {
                    lastError = t
                    if (target.exists()) target.delete()
                    onProgress(0f)
                }
            }
            lastError?.let { throw IllegalStateException(describe(it, "下载"), it) }

            require(target.length() > 1_000_000L) { "下载的文件不完整" }
            if (info.sizeBytes > 0) {
                require(target.length() == info.sizeBytes) { "文件大小不一致，可能没下载完整" }
            }
            if (info.sha256.isNotBlank()) {
                val actual = sha256(target)
                if (!actual.equals(info.sha256, ignoreCase = true)) {
                    target.delete()
                    throw IllegalStateException("校验失败：文件可能被篡改或下载不完整")
                }
            }
            target
        }
    }

    /** 原始地址 + 各代理前缀，去重后按顺序返回。 */
    private fun candidateApkUrls(apkUrl: String): List<String> {
        val list = mutableListOf(apkUrl)
        if (apkUrl.contains("github.com/")) {
            for (proxy in APK_PROXIES) {
                val candidate = proxy + apkUrl
                if (isAllowedUrl(candidate) && candidate !in list) list += candidate
            }
        }
        return list
    }

    private fun downloadFrom(
        url: String,
        target: File,
        info: UpdateInfo,
        onProgress: (Float) -> Unit
    ) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/octet-stream")
        }
        try {
            val code = conn.responseCode
            require(code in 200..299) { "下载失败（HTTP $code）" }
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: info.sizeBytes
            conn.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    var lastReport = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n <= 0) break
                        output.write(buffer, 0, n)
                        copied += n
                        if (total > 0 && copied - lastReport > 512 * 1024) {
                            lastReport = copied
                            onProgress((copied.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            onProgress(1f)
        } finally {
            conn.disconnect()
        }
    }

    /** 打开系统安装器。Android 8 起需要用户先允许「安装未知应用」。 */
    fun install(context: Context, apk: File): Result<Unit> = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return@runCatching
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apk
        )
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** 本地调试只放行模拟器回环地址，正式地址必须是 https。 */
    private fun isAllowedUrl(url: String): Boolean =
        url.startsWith("https://") ||
            url.startsWith("http://10.0.2.2") ||
            url.startsWith("http://127.0.0.1")

    private fun parse(body: String): UpdateInfo {
        val o = JSONObject(body)
        val info = UpdateInfo(
            versionCode = o.getInt("versionCode"),
            versionName = o.getString("versionName"),
            apkUrl = o.getString("apkUrl"),
            sha256 = o.optString("sha256", ""),
            sizeBytes = o.optLong("sizeBytes", 0L),
            notes = o.optString("notes", "")
        )
        require(info.versionCode > 0) { "更新信息不正确" }
        require(info.apkUrl.startsWith("https://") || isAllowedUrl(info.apkUrl)) { "APK 地址必须是 https" }
        return info
    }

    private fun httpGet(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 12_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Cache-Control", "no-cache")
        }
        return try {
            val code = conn.responseCode
            require(code in 200..299) { "HTTP $code" }
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /** 把底层异常翻译成车机上看得懂的话。 */
    private fun describe(t: Throwable, prefix: String = "检查更新"): String = when (t) {
        is SocketTimeoutException -> "${prefix}超时：网络太慢或连不上，请确认车机已联网后重试"
        is UnknownHostException -> "${prefix}失败：域名解析不了，车机可能没连上网"
        is java.net.ConnectException -> "${prefix}失败：连不上服务器，请检查网络"
        else -> "${prefix}失败：${t.message ?: t.javaClass.simpleName}"
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private const val USER_AGENT = "DolphinRange-Updater/1.0"
}
