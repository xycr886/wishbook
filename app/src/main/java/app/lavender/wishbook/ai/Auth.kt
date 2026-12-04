package app.lavender.wishbook.ai

import android.content.SharedPreferences
import android.util.Base64
import app.lavender.wishbook.data.JsonFmt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

@Serializable
internal data class Tokens(
    val access: String,
    val refresh: String,
    val idToken: String? = null,
    val expiresAt: Long,
    val scope: String = "",
    val email: String? = null,
)

/**
 * Sign in with ChatGPT（开源 / 本地应用的直连方式）：
 * 系统浏览器打开授权页 → 回调到本机 127.0.0.1 的临时端口 → 用 PKCE 换取令牌。
 * 不需要服务器，也没有 client secret。令牌只保存在本应用的私有存储里。
 */
internal class Auth(private val sp: SharedPreferences) {
    private val refreshLock = Mutex()
    @Volatile private var server: ServerSocket? = null

    /** 每台设备一个稳定且不透明的 ID */
    private val hostId: String
        get() = sp.getString("host_id", null) ?: "urn:uuid:${UUID.randomUUID()}".also {
            sp.edit().putString("host_id", it).apply()
        }

    /** 首次登录后 OpenAI 发给本应用的 client_id，之后重复使用 */
    private var clientId: String?
        get() = sp.getString("client_id", null)
        set(v) { sp.edit().putString("client_id", v).apply() }

    var tokens: Tokens?
        get() = sp.getString("tokens", null)?.let { runCatching { JsonFmt.decodeFromString(Tokens.serializer(), it) }.getOrNull() }
        private set(v) {
            sp.edit().apply { if (v == null) remove("tokens") else putString("tokens", JsonFmt.encodeToString(Tokens.serializer(), v)) }.apply()
        }

    // ───────────── 登录 ─────────────

    suspend fun login(openBrowser: suspend (String) -> Unit): Tokens = withContext(Dispatchers.IO) {
        val verifier = random(48)
        val challenge = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = random(24)
        val nonce = random(24)
        val loopback = InetAddress.getByName("127.0.0.1")
        val srv = runCatching { ServerSocket(1455, 4, loopback) }.getOrElse { ServerSocket(0, 4, loopback) }
        server = srv
        srv.soTimeout = 10 * 60 * 1000
        val redirect = "http://127.0.0.1:${srv.localPort}/auth/callback"
        val known = clientId
        val params = buildList {
            add("response_type" to "code")
            add("client_id" to (known ?: Siwc.DYNAMIC_CLIENT))
            add("redirect_uri" to redirect)
            add("scope" to Siwc.SCOPE)
            add("resource" to Siwc.RESOURCE)
            add("state" to state)
            add("nonce" to nonce)
            add("code_challenge" to challenge)
            add("code_challenge_method" to "S256")
            add("ext_agent_host_id" to hostId)
            if (known == null) add("agent_name_hint" to Siwc.APP_NAME)
            else tokens?.idToken?.let { add("id_token_hint" to it) }
        }
        val url = Siwc.AUTHORIZE + "?" + params.joinToString("&") { Http.enc(it.first) + "=" + Http.enc(it.second) }

        try {
            withContext(Dispatchers.Main) { openBrowser(url) }
            val query = waitForCallback(srv)
            if (query["state"] != state) throw AiError("登录校验失败，请重试")
            query["error"]?.let { throw AiError("登录没有完成：" + (query["error_description"] ?: it)) }
            val code = query["code"] ?: throw AiError("登录没有完成")
            val issued = query["client_id"] ?: known ?: throw AiError("应用注册没有完成，请重试")
            clientId = issued

            val c = Http.open(
                Siwc.TOKEN, "POST",
                body = Http.form(
                    "grant_type" to "authorization_code",
                    "client_id" to issued,
                    "code" to code,
                    "code_verifier" to verifier,
                    "redirect_uri" to redirect,
                    "resource" to Siwc.RESOURCE,
                ),
                type = "application/x-www-form-urlencoded",
            )
            val body = Http.text(c)
            if (c.responseCode !in 200..299) throw apiError(c.responseCode, body)
            val t = parseTokens(body, previous = null)
            val claims = t.idToken?.let { jwtPayload(it) }
            if (claims != null && claims.str("nonce") != null && claims.str("nonce") != nonce) throw AiError("登录校验失败，请重试")
            if (Siwc.PLAN_SCOPE !in t.scope.split(' ')) {
                throw AiError("登录成功，但这个账号没有授权使用 ChatGPT 套餐额度（需要 Plus 或 Pro）")
            }
            tokens = t
            t
        } finally {
            runCatching { srv.close() }
            server = null
        }
    }

    fun abortLogin() { runCatching { server?.close() } }

    /** 接收浏览器回调，只处理 /auth/callback，其他请求（如 favicon）回 404 */
    private fun waitForCallback(srv: ServerSocket): Map<String, String> {
        while (true) {
            srv.accept().use { s ->
                val line = s.getInputStream().bufferedReader().readLine() ?: return@use
                val target = line.split(' ').getOrNull(1) ?: return@use
                val out = s.getOutputStream()
                if (!target.startsWith("/auth/callback")) {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    return@use
                }
                val q = target.substringAfter('?', "").split('&').filter { '=' in it }.associate {
                    URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
                }
                val ok = q["code"] != null
                val html = callbackPage(ok).toByteArray()
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.size}\r\nConnection: close\r\n\r\n").toByteArray())
                out.write(html)
                out.flush()
                return q
            }
        }
    }

    private fun callbackPage(ok: Boolean) = """
        <!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>心愿簿</title></head>
        <body style="margin:0;font-family:sans-serif;background:#F7F4FC;color:#2C2152;text-align:center;padding:30vh 24px 0">
        <h2 style="font-weight:600">${if (ok) "登录成功" else "登录没有完成"}</h2>
        <p style="color:#6A6380">${if (ok) "可以回到心愿簿了" else "回到心愿簿重新试一次吧"}</p>
        <p><a href="wishbook://auth" style="display:inline-block;margin-top:16px;padding:14px 28px;border-radius:24px;background:#7B66C4;color:#fff;text-decoration:none">回到心愿簿</a></p>
        <script>setTimeout(function(){location.href='wishbook://auth'},400)</script>
        </body></html>
    """.trimIndent()

    // ───────────── 令牌 ─────────────

    /** 取一个有效的 access token，快过期时自动刷新（串行，防止轮换令牌冲突） */
    suspend fun accessToken(): String = refreshLock.withLock {
        val t = tokens ?: throw AiError("还没有登录 ChatGPT", needLogin = true)
        if (System.currentTimeMillis() < t.expiresAt - 60_000) return@withLock t.access
        withContext(Dispatchers.IO) {
            val id = clientId ?: throw AiError("请重新登录 ChatGPT", needLogin = true)
            val c = Http.open(
                Siwc.TOKEN, "POST",
                body = Http.form(
                    "grant_type" to "refresh_token",
                    "client_id" to id,
                    "refresh_token" to t.refresh,
                    "resource" to Siwc.RESOURCE,
                ),
                type = "application/x-www-form-urlencoded",
            )
            val body = Http.text(c)
            if (c.responseCode !in 200..299) {
                val e = apiError(c.responseCode, body)
                // 只有确定令牌失效才清除；网络等临时错误保留登录状态
                if (e.needLogin) {
                    tokens = null
                    throw AiError("登录已失效，请重新登录 ChatGPT", needLogin = true)
                }
                throw e
            }
            val nt = parseTokens(body, previous = t)
            tokens = nt
            nt.access
        }
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        val t = tokens
        tokens = null
        val id = clientId
        if (t != null && id != null) runCatching {
            val endpoint = Http.json(Http.text(Http.open(Siwc.DISCOVERY)))?.str("revocation_endpoint") ?: return@runCatching
            Http.text(Http.open(endpoint, "POST",
                body = Http.form("token" to t.refresh, "token_type_hint" to "refresh_token", "client_id" to id),
                type = "application/x-www-form-urlencoded"))
        }
    }

    private fun parseTokens(body: String, previous: Tokens?): Tokens {
        val o = Http.json(body) ?: throw AiError("登录服务返回了无法识别的内容")
        val access = o.str("access_token") ?: throw AiError("登录服务没有返回令牌")
        val idToken = o.str("id_token") ?: previous?.idToken
        val expiresIn = o.str("expires_in")?.toLongOrNull() ?: 3600
        return Tokens(
            access = access,
            refresh = o.str("refresh_token") ?: previous?.refresh ?: "",
            idToken = idToken,
            expiresAt = System.currentTimeMillis() + expiresIn * 1000,
            scope = o.str("scope") ?: previous?.scope ?: "",
            email = idToken?.let { jwtPayload(it)?.str("email") } ?: previous?.email,
        )
    }

    private fun jwtPayload(jwt: String): JsonObject? = runCatching {
        val part = jwt.split('.')[1]
        Http.json(String(Base64.decode(part, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)))
    }.getOrNull()

    private fun random(bytes: Int): String = b64url(ByteArray(bytes).also { SecureRandom().nextBytes(it) })
    private fun b64url(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
}
