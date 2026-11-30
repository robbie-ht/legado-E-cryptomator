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
        // 配置了 AI 翻译就优先用大模型, 文学文本更通顺
        if (AiTranslate.isConfigured) {
            val byAi = AiTranslate.translate(text, targetLang).getOrNull()
            if (!byAi.isNullOrBlank()) return@withContext Result.success(byAi)
        }
        val byGoogle = runCatching { google(text, targetLang) }.getOrNull()
        if (!byGoogle.isNullOrBlank()) return@withContext Result.success(byGoogle)
        val byMemory = runCatching { myMemory(text, targetLang) }.getOrNull()
        if (!byMemory.isNullOrBlank()) return@withContext Result.success(byMemory)
        Result.failure(IllegalStateException("翻译失败，请检查网络"))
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

    private fun myMemory(text: String, targetLang: String): String? {
        val lang = if (targetLang.contains("zh")) "zh-CN" else targetLang
        val url = "https://api.mymemory.translated.net/get?q=" +
                URLEncoder.encode(text, "UTF-8") + "&langpair=auto|$lang"
        val body = request(url) ?: return null
        val responseData = org.json.JSONObject(body).optJSONObject("responseData") ?: return null
        return responseData.optString("translatedText").ifBlank { null }
    }

    private fun request(url: String): String? = runCatching {
        okHttpClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body.string()
        }
    }.getOrNull()
}