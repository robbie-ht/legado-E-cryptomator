package io.legado.app.help.translate

import io.legado.app.help.http.okHttpClient
import io.legado.app.utils.getPrefString
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import splitties.init.appCtx
import java.util.concurrent.TimeUnit

/**
 * AI 翻译(OpenAI 兼容接口)
 *
 * 用户自己填 Base URL 和 API Key, 支持任何兼容
 * /v1/models 与 /v1/chat/completions 的服务:
 * 硅基流动、DeepSeek、Moonshot、OpenAI、各类中转等。
 */
object AiTranslate {

    private const val PREF_BASE_URL = "aiTranslateBaseUrl"
    private const val PREF_API_KEY = "aiTranslateApiKey"
    private const val PREF_MODEL = "aiTranslateModel"

    val baseUrl: String get() = appCtx.getPrefString(PREF_BASE_URL).orEmpty().trim()
    val apiKey: String get() = appCtx.getPrefString(PREF_API_KEY).orEmpty().trim()
    val model: String get() = appCtx.getPrefString(PREF_MODEL).orEmpty().trim()

    val isConfigured: Boolean get() = baseUrl.isNotBlank() && apiKey.isNotBlank()

    /**
     * 规范化接口地址: 接受 https://xxx、https://xxx/v1、https://xxx/v1/ 三种写法
     */
    private fun endpoint(path: String): String {
        var base = baseUrl.trimEnd('/')
        if (base.endsWith("/chat/completions")) {
            base = base.removeSuffix("/chat/completions")
        }
        if (!base.endsWith("/v1")) {
            base = "$base/v1"
        }
        return "$base/$path"
    }

    /**
     * 拉取可用模型列表
     */
    suspend fun fetchModels(baseUrlInput: String, key: String): Result<List<String>> =
        withContext(IO) {
            runCatching {
                val base = normalize(baseUrlInput)
                val request = Request.Builder()
                    .url("$base/models")
                    .addHeader("Authorization", "Bearer $key")
                    .get()
                    .build()
                val body = client().newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("获取模型失败(${resp.code})")
                    }
                    resp.body.string()
                }
                val root = JSONObject(body)
                val data = root.opt("data") ?: throw IllegalStateException("返回格式不支持")
                val models = arrayListOf<String>()
                when (data) {
                    is JSONArray -> {
                        for (i in 0 until data.length()) {
                            val item = data.opt(i)
                            when (item) {
                                is JSONObject -> item.optString("id").takeIf { it.isNotBlank() }
                                    ?.let { models.add(it) }

                                is String -> item.takeIf { it.isNotBlank() }?.let { models.add(it) }
                            }
                        }
                    }

                    else -> Unit
                }
                if (models.isEmpty()) throw IllegalStateException("没有可用模型")
                models.sorted()
            }
        }

    /**
     * 翻译文本
     */
    suspend fun translate(text: String, targetLang: String): Result<String> = withContext(IO) {
        runCatching {
            if (!isConfigured) throw IllegalStateException("未配置 AI 翻译")
            val target = TranslateHelper.labelOf(targetLang)
            val systemPrompt = "你是专业翻译引擎。把用户给出的文本翻译成$target，" +
                    "只输出译文，不要解释、不要加引号或前缀，保留原文的段落与换行。"
            val payload = JSONObject().apply {
                if (model.isNotBlank()) put("model", model)
                put("temperature", 0.3)
                put("stream", false)
                put(
                    "messages", JSONArray().apply {
                        put(JSONObject().put("role", "system").put("content", systemPrompt))
                        put(JSONObject().put("role", "user").put("content", text))
                    }
                )
            }
            val request = Request.Builder()
                .url(endpoint("chat/completions"))
                .addHeader("Authorization", "Bearer $apiKey")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
                .build()
            val body = client().newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("翻译失败(${resp.code})")
                }
                resp.body.string()
            }
            val content = JSONObject(body)
                .optJSONArray("choices")?.optJSONObject(0)
                ?.optJSONObject("message")?.optString("content")?.trim()
            if (content.isNullOrBlank()) throw IllegalStateException("翻译结果为空")
            content
        }
    }

    private fun normalize(input: String): String {
        var base = input.trim().trimEnd('/')
        if (base.endsWith("/chat/completions")) {
            base = base.removeSuffix("/chat/completions")
        }
        if (!base.endsWith("/v1")) {
            base = "$base/v1"
        }
        return base
    }

    private fun client() = okHttpClient.newBuilder()
        .callTimeout(90, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()
}