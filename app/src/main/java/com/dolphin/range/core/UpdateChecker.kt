package com.dolphin.range.core

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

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
        onProgress: (Float) -> Unit,
        onSpeed: (Float) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(isAllowedUrl(info.apkUrl)) { "下载地址必须是 https" }
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val target = File(dir, "DolphinRange-${info.versionName}.apk")
            if (target.exists()) target.delete()

            // 先并行试一下每个地址的前 64 KB，按实测速度排序，最快的先下。
            val probes = probeAll(candidateApkUrls(info.apkUrl))
            val ordered = probes.filter { it.ok }.sortedByDescending { it.bytes.toDouble() / it.millis } +
                probes.filterNot { it.ok }

            var lastError: Throwable? = null
            for (probe in ordered) {
                try {
                    target.delete()
                    val total = probe.total.takeIf { it > 0 } ?: info.sizeBytes
                    try {
                        downloadMulti(probe.url, target, total, onProgress, onSpeed)
                    } catch (t: Throwable) {
                        // 代理不认 Range、或某一段断了，就退回单线程重下一次。
                        onProgress(0f)
                        target.delete()
                        downloadSequential(probe.url, target, total, onProgress, onSpeed)
                    }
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

    private data class Probe(
        val url: String,
        val total: Long,
        val bytes: Long,
        val millis: Long,
        val ok: Boolean
    )

    /** 并行测速：各地址同时拉 64 KB，谁快用谁。连不上的排到最后。 */
    private suspend fun probeAll(urls: List<String>): List<Probe> = coroutineScope {
        urls.map { url -> async(Dispatchers.IO) { probe(url) } }.awaitAll()
    }

    private fun probe(url: String): Probe {
        val started = System.currentTimeMillis()
        val conn = open(url).apply {
            connectTimeout = 4_000
            readTimeout = 6_000
            setRequestProperty("Range", "bytes=0-${PROBE_BYTES - 1}")
            setRequestProperty("Accept-Encoding", "identity")
        }
        var bytes = 0L
        var total = 0L
        return try {
            val code = conn.responseCode
            require(code in 200..299) { "HTTP $code" }
            total = if (code == HttpURLConnection.HTTP_PARTIAL) {
                parseContentRangeTotal(conn.getHeaderField("Content-Range"))
            } else {
                conn.contentLengthLong
            }
            val buffer = ByteArray(16 * 1024)
            conn.inputStream.use { input ->
                while (bytes < PROBE_BYTES) {
                    val want = minOf(buffer.size.toLong(), PROBE_BYTES - bytes).toInt()
                    val n = input.read(buffer, 0, want)
                    if (n <= 0) break
                    bytes += n
                }
            }
            Probe(url, total, bytes, (System.currentTimeMillis() - started).coerceAtLeast(1), bytes > 0)
        } catch (t: Throwable) {
            Probe(url, 0L, 0L, (System.currentTimeMillis() - started).coerceAtLeast(1), false)
        } finally {
            conn.disconnect()
        }
    }

    private fun parseContentRangeTotal(header: String?): Long =
        header?.substringAfterLast('/')?.trim()?.toLongOrNull() ?: 0L

    /**
     * 多线程分段下载：把文件切成 2~4 段同时拉，单连接被限速时能明显变快。
     * 服务器不支持 Range 就抛异常，由上层退回单线程。
     */
    private suspend fun downloadMulti(
        url: String,
        target: File,
        total: Long,
        onProgress: (Float) -> Unit,
        onSpeed: (Float) -> Unit
    ) = coroutineScope {
        val chunkCount = when {
            total <= 0L -> 1
            total >= 4L * 1024 * 1024 -> 4
            total >= 2L * 1024 * 1024 -> 2
            else -> 1
        }
        if (chunkCount == 1) {
            downloadSequential(url, target, total, onProgress, onSpeed)
            return@coroutineScope
        }

        RandomAccessFile(target, "rw").use { it.setLength(total) }
        val counters = Array(chunkCount) { AtomicLong(0L) }
        val tracker = ProgressTracker(total, onProgress, onSpeed) {
            counters.sumOf { c -> c.get() }
        }
        val chunkSize = (total + chunkCount - 1) / chunkCount
        val jobs = (0 until chunkCount).map { index ->
            val start = index * chunkSize
            val end = minOf(total - 1, start + chunkSize - 1)
            async(Dispatchers.IO) {
                fetchRange(url, target, start, end, counters[index], tracker)
            }
        }
        try {
            jobs.awaitAll()
        } catch (t: Throwable) {
            jobs.forEach { it.cancel() }
            throw t
        }
        val written = counters.sumOf { it.get() }
        require(written == total) { "分段下载不完整" }
        tracker.finish()
    }

    private fun fetchRange(
        url: String,
        target: File,
        start: Long,
        end: Long,
        counter: AtomicLong,
        tracker: ProgressTracker
    ) {
        val length = end - start + 1
        val conn = open(url).apply {
            connectTimeout = 15_000
            readTimeout = 45_000
            setRequestProperty("Range", "bytes=$start-$end")
            setRequestProperty("Accept-Encoding", "identity")
        }
        try {
            val code = conn.responseCode
            require(code == HttpURLConnection.HTTP_PARTIAL) { "分段下载不被支持（HTTP $code）" }
            RandomAccessFile(target, "rw").use { raf ->
                raf.seek(start)
                conn.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var written = 0L
                    while (written < length) {
                        val want = minOf(buffer.size.toLong(), length - written).toInt()
                        val n = input.read(buffer, 0, want)
                        if (n <= 0) break
                        raf.write(buffer, 0, n)
                        written += n
                        counter.set(written)
                        tracker.tick()
                    }
                    require(written == length) { "分段下载中断" }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadSequential(
        url: String,
        target: File,
        totalHint: Long,
        onProgress: (Float) -> Unit,
        onSpeed: (Float) -> Unit
    ) {
        val conn = open(url).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Accept-Encoding", "identity")
        }
        try {
            val code = conn.responseCode
            require(code in 200..299) { "下载失败（HTTP $code）" }
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: totalHint
            val counter = AtomicLong(0L)
            val tracker = ProgressTracker(total, onProgress, onSpeed) { counter.get() }
            conn.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n <= 0) break
                        output.write(buffer, 0, n)
                        counter.addAndGet(n.toLong())
                        tracker.tick()
                    }
                }
            }
            tracker.finish()
        } finally {
            conn.disconnect()
        }
    }

    /** 进度 + 实时速度（字节/秒），多个线程同时写，节流到约每 250ms 一次。 */
    private class ProgressTracker(
        private val total: Long,
        private val onProgress: (Float) -> Unit,
        private val onSpeed: (Float) -> Unit,
        private val bytes: () -> Long
    ) {
        private var lastMs = System.currentTimeMillis()
        private var lastBytes = 0L
        private var lastEmit = 0L

        @Synchronized
        fun tick() {
            val now = System.currentTimeMillis()
            if (now - lastEmit < 250) return
            lastEmit = now
            val done = bytes()
            if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 1f))
            val dt = (now - lastMs) / 1000f
            if (dt >= 0.25f) {
                onSpeed(((done - lastBytes) / dt).coerceAtLeast(0f))
                lastMs = now
                lastBytes = done
            }
        }

        @Synchronized
        fun finish() {
            onProgress(1f)
            onSpeed(0f)
        }
    }

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
        }

    /** 安装器是否真的被拉起；仅打开了设置页时返回 SETTINGS_OPENED。 */
    enum class InstallOutcome { LAUNCHED, SETTINGS_OPENED }

    /**
     * 打开系统安装器。
     *
     * 注意顺序：先直接拉起安装器，失败后才去设置页。
     * 部分车机（DiLink 3.0）的 `canRequestPackageInstalls()` 会误报 false，
     * 而且系统里根本没有 `MANAGE_UNKNOWN_APP_SOURCES` 这个页面，
     * 以前先跳设置会直接 ActivityNotFound，安装器反而没机会打开。
     */
    fun install(context: Context, apk: File, targetVersionCode: Int): Result<InstallOutcome> = runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apk
        )
        val request = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(request) }.isSuccess) {
            markInstalling(context, targetVersionCode, apk)
            return@runCatching InstallOutcome.LAUNCHED
        }
        if (openInstallSettings(context)) {
            InstallOutcome.SETTINGS_OPENED
        } else {
            throw IllegalStateException("车机没有可用的安装器，请把 APK 复制到 U 盘，用系统文件管理器安装")
        }
    }

    /** 依次尝试几个可能存在的设置页，返回是否成功打开。 */
    private fun openInstallSettings(context: Context): Boolean {
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                add(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}")
                    )
                )
            }
            add(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${context.packageName}")
                )
            )
            add(Intent(Settings.ACTION_SECURITY_SETTINGS))
            add(Intent(Settings.ACTION_SETTINGS))
        }
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) return true
        }
        return false
    }

    /**
     * 把已下载的 APK 另存到「下载/海豚续航更新」。
     * 系统安装器被车机限制时，可以到系统文件管理器里手动安装。
     * Android 10+ 走 MediaStore，不需要存储权限。
     */
    fun exportApk(context: Context, apk: File): Result<String> = runCatching {
        val name = apk.name.ifBlank { "DolphinRange.apk" }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val relative = "${Environment.DIRECTORY_DOWNLOADS}/$EXPORT_DIR/"
            val uri = resolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, APK_MIME)
                    put(MediaStore.Downloads.RELATIVE_PATH, relative)
                }
            ) ?: throw IllegalStateException("无法创建下载文件")
            resolver.openOutputStream(uri)?.use { out ->
                apk.inputStream().use { it.copyTo(out) }
            } ?: throw IllegalStateException("无法写入下载文件")
            "下载/$EXPORT_DIR/$name"
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                EXPORT_DIR
            )
            if (!dir.exists()) dir.mkdirs()
            val target = File(dir, name)
            apk.copyTo(target, overwrite = true)
            target.absolutePath
        }
    }

    /** 记下「正在安装哪个版本」，安装成功重启后据此删除残留的安装包。 */
    private fun markInstalling(context: Context, versionCode: Int, apk: File) {
        context.getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_PENDING_VERSION_CODE, versionCode)
            .putString(KEY_PENDING_APK_NAME, apk.name)
            .apply()
    }

    /**
     * App 启动时调用：如果新版本确实已经装上（或装上了更新的版本），
     * 就删掉缓存里下载的 APK 和「下载/海豚续航更新」里另存的那份。
     * 安装被取消/失败时版本号没变，文件会保留，方便重试。
     */
    fun cleanupAfterUpdate(context: Context) {
        val prefs = context.getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE)
        val pending = prefs.getInt(KEY_PENDING_VERSION_CODE, 0)
        if (pending <= 0) return
        if (currentVersionCode(context) < pending) return

        val name = prefs.getString(KEY_PENDING_APK_NAME, null)
        if (!name.isNullOrBlank()) {
            runCatching { File(context.cacheDir, "updates/$name").delete() }
            runCatching { deleteExported(context, name) }
        }
        // 顺手清掉缓存目录里的旧安装包；当前版本的包可能是刚从市场下载的，先留着。
        runCatching {
            val current = "DolphinRange-${currentVersionName(context)}.apk"
            File(context.cacheDir, "updates").listFiles()?.forEach {
                if (it.isFile && it.name != current) it.delete()
            }
        }
        prefs.edit().clear().apply()
    }

    /** 删除「下载/海豚续航更新」里由本 App 另存的同名 APK。 */
    private fun deleteExported(context: Context, name: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val relative = "${Environment.DIRECTORY_DOWNLOADS}/$EXPORT_DIR/"
            resolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH}=?",
                arrayOf(name, relative),
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    runCatching {
                        resolver.delete(
                            Uri.withAppendedPath(
                                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                                id.toString()
                            ),
                            null,
                            null
                        )
                    }
                }
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                EXPORT_DIR
            )
            runCatching { File(dir, name).delete() }
        }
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
    private const val APK_MIME = "application/vnd.android.package-archive"
    private const val EXPORT_DIR = "海豚续航更新"
    private const val UPDATE_PREFS = "dolphin_update"
    private const val KEY_PENDING_VERSION_CODE = "pendingVersionCode"
    private const val KEY_PENDING_APK_NAME = "pendingApkName"

    /** 测速时每个地址先拉这么多字节。 */
    private const val PROBE_BYTES = 64 * 1024L
}
