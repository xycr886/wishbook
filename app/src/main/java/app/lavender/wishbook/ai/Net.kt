package app.lavender.wishbook.ai

import app.lavender.wishbook.data.JsonFmt
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Sign in with ChatGPT 的固定地址，见 developers.openai.com/siwc */
internal object Siwc {
    const val AUTHORIZE = "https://auth.openai.com/api/accounts/authorize"
    const val TOKEN = "https://auth.openai.com/api/accounts/oauth/token"
    const val DISCOVERY = "https://auth.openai.com/.well-known/openid-configuration"
    const val RESOURCE = "https://api.openai.com/v1"
    const val API = "https://api.openai.com/v1"
    const val SCOPE = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"
    const val PLAN_SCOPE = "chatgpt.tokens.use.direct"
    const val DYNAMIC_CLIENT = "dynamic_agent_client"
    const val APP_NAME = "Wishbook"
}

class AiError(
    message: String,
    val needLogin: Boolean = false,
    val code: String? = null,
    val param: String? = null,
) : Exception(message)

internal object Http {
    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    fun form(vararg p: Pair<String, String>) = p.joinToString("&") { enc(it.first) + "=" + enc(it.second) }

    fun open(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        type: String? = null,
        readTimeoutMs: Int = 180_000,
    ): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 20_000
        c.readTimeout = readTimeoutMs
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", type ?: "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        return c
    }

    fun text(c: HttpURLConnection): String =
        (if (c.responseCode in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader()?.use { it.readText() } ?: ""

    fun json(s: String): JsonObject? = runCatching { JsonFmt.parseToJsonElement(s).jsonObject }.getOrNull()
}

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

/** 把 OpenAI 的错误响应翻译成用户看得懂的中文 */
internal fun apiError(http: Int, body: String): AiError {
    val o = Http.json(body)
    val err = o?.get("error") as? JsonObject
    val code = err?.str("code") ?: o?.str("error")
    val param = err?.str("param")
    val detail = err?.str("message") ?: o?.str("detail") ?: o?.str("error_description")
    return friendlyError(http, code, param, detail)
}

internal fun friendlyError(http: Int, code: String?, param: String?, detail: String?): AiError = when (code) {
    "subscription_sharing_usage_limit_exceeded" ->
        AiError("ChatGPT 套餐的额度暂时用完了，可以在 ChatGPT 设置里查看用量", code = code)
    "subscription_sharing_usage_unavailable" ->
        AiError("ChatGPT 暂时不可用，过一会儿再试试", code = code)
    "subscription_sharing_user_not_eligible" ->
        AiError("这个 ChatGPT 账号不能使用套餐额度（需要 Plus 或 Pro）", code = code)
    "subscription_sharing_invalid_user", "invalid_grant", "refresh_token_reused", "refresh_token_expired" ->
        AiError("登录已失效，请重新登录 ChatGPT", needLogin = true, code = code)
    "subscription_sharing_unsupported_capability" ->
        AiError("模型不支持这个参数：${param ?: "未知"}", code = code, param = param)
    else -> when (http) {
        401 -> AiError("登录已失效，请重新登录 ChatGPT", needLogin = true, code = code)
        else -> AiError("请求失败（$http）" + (detail?.let { "：$it" } ?: ""), code = code, param = param)
    }
}
