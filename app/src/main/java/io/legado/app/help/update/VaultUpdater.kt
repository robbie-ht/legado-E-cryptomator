package io.legado.app.help.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import io.legado.app.constant.AppConst
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.http.okHttpClient
import io.legado.app.utils.getPrefString
import io.legado.app.utils.toastOnUi
import splitties.init.appCtx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File

/**
 * 自动更新: 从 GitHub Releases 拉取最新版本
 *
 * 约定 release 里的 APK 资源名形如 legado-vault-<versionName>.apk,
 * 版本号直接取文件名, 避免 tag 命名不统一导致版本比较出错.
 */
object VaultUpdater {

    private const val REPO = "robbie-ht/legado-E-cryptomator"
    private const val API_LATEST = "https://api.github.com/repos/$REPO/releases/latest"
    private const val API_RELEASES = "https://api.github.com/repos/$REPO/releases?per_page=20"

    /**
     * GitHub API 匿名访问只有 60 次/小时，超了返回 403。
     * releases.atom 不受这个限制，作为兜底：只用来发现版本号，下载链接按命名规则拼。
     */
    private const val ATOM_FEED = "https://github.com/$REPO/releases.atom"
    private const val DOWNLOAD_BASE = "https://github.com/$REPO/releases/download"

    /** 更新渠道: stable=正式版(main 的 release), beta=测试版(dev 的预发布) */
    const val CHANNEL_STABLE = "stable"
    const val CHANNEL_BETA = "beta"
    private const val PREF_CHANNEL = "updateChannel"

    fun channel(): String =
        appCtx.getPrefString(PREF_CHANNEL).orEmpty().ifBlank { CHANNEL_STABLE }

    // 兼容测试版资源名 legado-vault-dev-<version>.apk
    private val assetRegex =
        Regex("legado-vault-(?:dev-)?(\\d+(?:\\.\\d+){2})\\.apk", RegexOption.IGNORE_CASE)

    data class Release(
        val version: String,
        val notes: String,
        val downloadUrl: String,
        val fileName: String
    )

    /** 检查结果: release 为 null 表示没有更新; latestVersion 是当前渠道的最新版本号 */
    data class CheckResult(val release: Release?, val latestVersion: String?)

    fun check(scope: CoroutineScope): Coroutine<CheckResult> {
        return Coroutine.async(scope) {
            val release = if (channel() == CHANNEL_BETA) {
                fetchBetaRelease()
            } else {
                fetchLatestRelease()
            } ?: return@async CheckResult(null, null)
            val newer = isNewer(release.version, AppConst.appInfo.versionName)
            CheckResult(if (newer) release else null, release.version)
        }
    }

    /**
     * 本地版本是否比当前渠道的最新版本还新(即装了测试版却在正式渠道)
     */
    fun localAheadOfChannel(latest: String?): Boolean {
        if (latest.isNullOrBlank()) return false
        return isNewer(AppConst.appInfo.versionName, latest)
    }

    /** 正式版: 最新非预发布 */
    private fun fetchLatestRelease(): Release? {
        runCatching { request(API_LATEST) }.getOrNull()
            ?.let { body -> parseRelease(body)?.let { return it } }
        // API 不可用(限流/网络)时走 atom
        return fetchFromAtom(beta = false)
    }

    /** 测试版: releases 列表里第一个 prerelease */
    private fun fetchBetaRelease(): Release? {
        runCatching {
            val body = request(API_RELEASES)
            val array = org.json.JSONArray(body)
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                if (!item.optBoolean("prerelease")) continue
                parseRelease(item.toString())?.let { return it }
            }
        }
        // API 不可用(限流/网络)时走 atom
        return fetchFromAtom(beta = true)
    }

    /**
     * 从 releases.atom 解析版本。
     * 只取版本号，下载地址按 release 资产命名规则拼：legado-vault-<版本>.apk
     */
    private fun fetchFromAtom(beta: Boolean): Release? {
        val xml = request(ATOM_FEED)
        val entryRegex = Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL)
        val tagRegex = Regex("releases/tag/([^\"<]+)")
        val titleRegex = Regex("<title>([^<]*)</title>")
        for (entry in entryRegex.findAll(xml)) {
            val body = entry.groupValues[1]
            val tag = tagRegex.find(body)?.groupValues?.get(1) ?: continue
            val isBeta = tag.startsWith("dev-")
            if (isBeta != beta) continue
            val version = tag.removePrefix("dev-").removePrefix("v")
            if (!version.matches(Regex("\\d+(\\.\\d+){2}"))) continue
            val fileName = "legado-vault-$version.apk"
            val notes = titleRegex.find(body)?.groupValues?.get(1).orEmpty()
            return Release(version, notes, "$DOWNLOAD_BASE/$tag/$fileName", fileName)
        }
        return null
    }

    /**
     * 请求失败一律抛异常，让上层能如实提示，
     * 不能把「网络不通 / 被限流」伪装成「已是最新」。
     */
    private fun request(url: String): String {
        okHttpClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            android.util.Log.d("VaultUpdater", "GET $url -> HTTP ${resp.code}")
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}")
            }
            return resp.body.string()
        }
    }

    /**
     * 拉取最近几个 release(用于 latest 里没有 APK 时的兜底)
     */
    private fun parseRelease(body: String): Release? {
        return runCatching {
            val json = JSONObject(body)
            val notes = json.optString("body")
            val assets = json.optJSONArray("assets") ?: return null
            // 同一个 release 里可能补传过多个 APK, 取版本号最大的那个
            var best: Release? = null
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name")
                val url = asset.optString("browser_download_url")
                if (url.isBlank()) continue
                val version = assetRegex.find(name)?.groupValues?.get(1) ?: continue
                if (best == null || isNewer(version, best.version)) {
                    best = Release(version, notes, url, name)
                }
            }
            best
        }.getOrNull()
    }

    /**
     * 远端版本是否比本地新
     * versionName 形如 3.26.112711 (3 + yy.MMddHH), 逐段做数值比较
     */
    fun isNewer(remote: String, local: String): Boolean {
        val r = versionSegments(remote)
        val l = versionSegments(local)
        if (r.isEmpty() || l.isEmpty()) return false
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }
            val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    /**
     * 取每段里的前导数字, 兼容 3.26.12010832debug 这类带后缀的 versionName
     */
    private fun versionSegments(version: String): List<Int> =
        version.split(".").mapNotNull { seg ->
            Regex("^\\d+").find(seg.trim())?.value?.toIntOrNull()
        }

    /**
     * 下载并拉起系统安装界面
     */
    fun downloadAndInstall(
        context: Context,
        release: Release,
        onProgress: ((Int) -> Unit)? = null,
        onError: ((String) -> Unit)? = null
    ) {
        Coroutine.async {
            try {
                val dir = context.getExternalFilesDir("update") ?: File(context.cacheDir, "update")
                dir.mkdirs()
                val file = File(dir, release.fileName)
                okHttpClient.newCall(Request.Builder().url(release.downloadUrl).build())
                    .execute().use { resp ->
                        if (!resp.isSuccessful) {
                            throw IllegalStateException("下载失败(${resp.code})")
                        }
                        val body = resp.body
                        val total = body.contentLength()
                        body.byteStream().use { input ->
                            file.outputStream().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                var read = 0L
                                while (true) {
                                    val n = input.read(buffer)
                                    if (n <= 0) break
                                    output.write(buffer, 0, n)
                                    read += n
                                    if (total > 0) {
                                        onProgress?.invoke((read * 100 / total).toInt())
                                    }
                                }
                            }
                        }
                    }
                withContext(Main) {
                    installApk(context, file) {
                        onError?.invoke("没找到可用的安装器, 请到文件管理里手动安装\n${file.absolutePath}")
                    }
                }
            } catch (e: Exception) {
                withContext(Main) {
                    onError?.invoke(e.localizedMessage ?: "下载失败")
                }
            }
        }
    }

    /**
     * 拉起系统安装器
     */
    fun installApk(context: Context, file: File, onFail: (() -> Unit)? = null) {
        runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileProvider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            context.toastOnUi("打开安装器失败: ${it.localizedMessage}")
            onFail?.invoke()
        }
    }
}