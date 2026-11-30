package io.legado.app.help.translate

import io.legado.app.help.http.okHttpClient
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import java.net.URLEncoder

/**
 * 阅读界面划词翻译
 *
 * 主用 Google 的 translate_a/single 免费接口, 失败时退到 MyMemory。
 */
object TranslateHelper {

    data class Lang(val code: String, val label: String)

    val languages = listOf(
        Lang("zh-CN", "简体中文"),
        Lang("zh-TW", "繁體中文"),
        Lang("en", "英语"),
        Lang("ja", "日语"),
        Lang("ko", "韩语"),
        Lang("fr", "法语"),
        Lang("de", "德语"),
        Lang("ru", "俄语"),
        Lang("es", "西班牙语"),
        Lang("it", "意大利语"),
        Lang("pt", "葡萄牙语")
    )

    fun labelOf(code: String?): String =
        languages.firstOrNull { it.code == code }?.label ?: "简体中文"

    suspend fun translate(text: String, targetLang: String): Result<String> = withContext(IO) {
        if (text.isBlank()) return@withContext Result.success("")
        val sourceLang = detectSourceLang(text)
        if (sourceLang == targetLang) {
            return@withContext Result.failure(IllegalStateException("原文已经是目标语言"))
        }
        // 配置了 AI 翻译就优先用大模型, 文学文本更通顺
        if (AiTranslate.isConfigured) {
            AiTranslate.translate(text, targetLang).onSuccess {
                if (it.isNotBlank()) return@withContext Result.success(it)
            }
        }
        val byGoogle = runCatching { google(text, targetLang) }.getOrNull()
        if (!byGoogle.isNullOrBlank()) return@withContext Result.success(byGoogle)
        // MyMemory 不支持 auto, 必须给出具体源语言
        val byMemory = runCatching { myMemory(text, sourceLang, targetLang) }.getOrNull()
        if (!byMemory.isNullOrBlank()) return@withContext Result.success(byMemory)
        Result.failure(IllegalStateException("翻译失败，请检查网络或在设置里配置 AI 翻译"))
    }

    /**
     * 粗略判源语言: 片假名/平假名 -> 日, 谚文 -> 韩, 汉字 -> 中, 拉丁 -> 英
     */
    private fun detectSourceLang(text: String): String {
        var hira = 0
        var hangul = 0
        var cjk = 0
        var latin = 0
        for (c in text.take(200)) {
            when (c.code) {
                in 0x3040..0x30FF -> hira++
                in 0xAC00..0xD7AF -> hangul++
                in 0x4E00..0x9FFF -> cjk++
                in 0x41..0x7A -> latin++
            }
        }
        return when {
            hira > 0 -> "ja"
            hangul > 0 -> "ko"
            cjk > 0 -> "zh-CN"
            latin > 0 -> "en"
            else -> "en"
        }
    }

    private fun google(text: String, targetLang: String): String? {
        val url = "https://translate.googleapis.com/translate_a/single" +
                "?client=gtx&sl=auto&tl=$targetLang&dt=t&q=" +
                URLEncoder.encode(text, "UTF-8")
        val body = request(url) ?: return null
        val root = JSONArray(body)
        val segments = root.optJSONArray(0) ?: return null
        val sb = StringBuilder()
        for (i in 0 until segments.length()) {
            val seg = segments.optJSONArray(i) ?: continue
            seg.optString(0).takeIf { it.isNotEmpty() }?.let { sb.append(it) }
        }
        return sb.toString().ifBlank { null }
    }

    private fun myMemory(text: String, sourceLang: String, targetLang: String): String? {
        val target = if (targetLang.contains("zh")) "zh-CN" else targetLang
        val source = if (sourceLang.contains("zh")) "zh-CN" else sourceLang
        if (source == target) return null
        val url = "https://api.mymemory.translated.net/get?q=" +
                URLEncoder.encode(text, "UTF-8") + "&langpair=$source|$target"
        val body = request(url) ?: return null
        val json = org.json.JSONObject(body)
        // 出错时 translatedText 里塞的是 "AUTO IS AN INVALID SOURCE LANGUAGE..." 这类提示
        val status = json.optString("responseStatus")
        if (status.isNotBlank() && status != "200") return null
        val responseData = json.optJSONObject("responseData") ?: return null
        val translated = responseData.optString("translatedText")
        if (translated.isBlank()) return null
        if (translated.contains("INVALID SOURCE LANGUAGE", true)) return null
        if (translated.contains("NO CONTENT", true)) return null
        return translated
    }

    private fun request(url: String): String? = runCatching {
        okHttpClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body.string()
        }
    }.getOrNull()
}