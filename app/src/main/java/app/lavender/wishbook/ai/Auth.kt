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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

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
    private companion object {
        const val CALLBACK_WAIT_MS = 5 * 60 * 1000L
        const val CONNECTION_READ_MS = 2_000
        const val CLOCK_SKEW_MS = 5 * 60 * 1000L
    }

    private val refreshLock = Mutex()
    private val server = AtomicReference<ServerSocket?>()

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

    suspend fun login(
        openBrowser: suspend (String) -> Unit,
        onStage: (String) -> Unit,
    ): Tokens = withContext(Dispatchers.IO) {
        val verifier = random(48)
        val challenge = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = random(24)
        val nonce = random(24)
        val loopback = InetAddress.getByName("127.0.0.1")
        val srv = runCatching { ServerSocket(1455, 4, loopback) }.getOrElse { ServerSocket(0, 4, loopback) }
        server.set(srv)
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
            onStage("等待浏览器回跳…\n在浏览器里登录并授权后，回到心愿簿即可")
            withContext(Dispatchers.Main) { openBrowser(url) }
            val query = waitForCallback(srv, state)
            onStage("已收到浏览器回调，正在向 OpenAI 换取登录凭证…")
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
                readTimeoutMs = 30_000,
            )
            val body = try {
                Http.text(c)
            } catch (_: SocketTimeoutException) {
                throw AiError("已收到浏览器回调，但 OpenAI 凭证响应超时")
            }
            if (c.responseCode !in 200..299) throw apiError(c.responseCode, body)
            val t = parseTokens(body, previous = null)
            onStage("正在校验登录信息…")
            verifyIdToken(t.idToken ?: throw AiError("登录服务没有返回 ID token"), issued, nonce)
            if (Siwc.PLAN_SCOPE !in t.scope.split(' ')) {
                throw AiError("登录成功，但这个账号没有授权使用 ChatGPT 套餐额度（需要 Plus 或 Pro）")
            }
            tokens = t
            t
        } finally {
            runCatching { srv.close() }
            server.compareAndSet(srv, null)
        }
    }

    fun abortLogin() { runCatching { server.getAndSet(null)?.close() } }

    private fun waitForCallback(srv: ServerSocket, expectedState: String): Map<String, String> {
        // 登录可能要收邮件或做两步验证，给足时间
        val deadline = android.os.SystemClock.elapsedRealtime() + CALLBACK_WAIT_MS
        while (true) {
            val remaining = deadline - android.os.SystemClock.elapsedRealtime()
            if (remaining <= 0) throw AiError("5 分钟内没有收到浏览器的登录回调，请重试")
            srv.soTimeout = remaining.toInt()
            val socket = try {
                srv.accept()
            } catch (_: SocketTimeoutException) {
                throw AiError("5 分钟内没有收到浏览器的登录回调，请重试")
            }
            socket.use { client ->
                // 每条连接单独限时：浏览器的预连接可能一个字节都不发，不能让它挡住真正的回调
                client.soTimeout = minOf(CONNECTION_READ_MS, remaining.toInt())
                try {
                    val reader = client.getInputStream().bufferedReader()
                    val request = reader.readLine()?.split(' ') ?: return@use
                    val target = request.getOrNull(1) ?: return@use
                    repeat(64) {
                        val header = reader.readLine() ?: return@use
                        if (header.isEmpty()) {
                            val path = target.substringBefore('?')
                            if (request[0] == "GET" && path == "/") {
                                respond(client, "200 OK", "Wishbook 回调监听正常")
                                return@use
                            }
                            if (request[0] != "GET" || path != "/auth/callback") {
                                respond(client, "404 Not Found", "")
                                return@use
                            }
                            val query = target.substringAfter('?', "").split('&').filter { '=' in it }.associate {
                                URLDecoder.decode(it.substringBefore('='), "UTF-8") to
                                    URLDecoder.decode(it.substringAfter('='), "UTF-8")
                            }
                            if (query["state"] != expectedState) {
                                respond(client, "400 Bad Request", "这不是当前登录的回调，请回到心愿簿")
                                return@use
                            }
                            runCatching { respond(client, "200 OK", callbackPage(query["code"] != null)) }
                            return query
                        }
                    }
                } catch (_: java.io.IOException) {
                    // 不完整的连接直接丢掉，继续等当前这次登录的回调
                } catch (_: IllegalArgumentException) {
                    // URL 编码不合法，同样忽略
                }
            }
        }
    }

    private fun respond(client: java.net.Socket, status: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        val output = client.getOutputStream()
        output.write(header.toByteArray(Charsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    private fun callbackPage(ok: Boolean) = """
        <!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>心愿簿</title></head>
        <body style="margin:0;font-family:sans-serif;background:#F7F4FC;color:#2C2152;text-align:center;padding:30vh 24px 0">
        <h2 style="font-weight:600">${if (ok) "已收到授权" else "登录没有完成"}</h2>
        <p style="color:#6A6380">${if (ok) "请回到心愿簿，App 正在完成登录" else "回到心愿簿重新试一次吧"}</p>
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

    /** 按官方文档校验 ID token：签名（OpenAI JWKS）、签发方、受众、过期时间、nonce */
    private fun verifyIdToken(jwt: String, clientId: String, nonce: String) {
        val parts = jwt.split('.')
        if (parts.size != 3) throw AiError("ID token 格式不对")
        val header = runCatching { Http.json(String(b64dec(parts[0]))) }.getOrNull() ?: throw AiError("ID token 格式不对")
        val claims = jwtPayload(jwt) ?: throw AiError("ID token 格式不对")
        if (header.str("alg") != "RS256") throw AiError("ID token 的签名算法不支持：${header.str("alg")}")

        val discovery = Http.json(Http.text(Http.open(Siwc.DISCOVERY, readTimeoutMs = 30_000)))
            ?: throw AiError("无法读取 OpenAI 登录配置")
        val issuer = discovery.str("issuer")
        if (issuer != null && claims.str("iss") != issuer) throw AiError("ID token 的签发方不对")
        val audiences = when (val aud = claims["aud"]) {
            is JsonArray -> aud.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            is JsonPrimitive -> listOfNotNull(aud.contentOrNull)
            else -> emptyList()
        }
        if (clientId !in audiences) throw AiError("ID token 不是签发给本应用的")
        val exp = claims.str("exp")?.toLongOrNull() ?: throw AiError("ID token 缺少过期时间")
        if (exp * 1000 < System.currentTimeMillis() - CLOCK_SKEW_MS) throw AiError("ID token 已过期，请检查手机时间后重试")
        if (claims.str("nonce") != nonce) throw AiError("登录校验失败（nonce 不匹配），请重试")

        val jwksUri = discovery.str("jwks_uri") ?: throw AiError("无法读取 OpenAI 签名公钥地址")
        val keys = (Http.json(Http.text(Http.open(jwksUri, readTimeoutMs = 30_000)))?.get("keys") as? JsonArray).orEmpty()
            .filterIsInstance<JsonObject>().filter { it.str("kty") == "RSA" }
        val kid = header.str("kid")
        val jwk = keys.firstOrNull { it.str("kid") == kid } ?: keys.singleOrNull() ?: throw AiError("找不到 ID token 的签名公钥")
        val key = KeyFactory.getInstance("RSA").generatePublic(
            RSAPublicKeySpec(BigInteger(1, b64dec(jwk.str("n")!!)), BigInteger(1, b64dec(jwk.str("e")!!)))
        )
        val valid = Signature.getInstance("SHA256withRSA").run {
            initVerify(key)
            update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
            verify(b64dec(parts[2]))
        }
        if (!valid) throw AiError("ID token 签名校验失败")
    }

    private fun b64dec(s: String): ByteArray = Base64.decode(s, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    private fun jwtPayload(jwt: String): JsonObject? = runCatching {
        val part = jwt.split('.')[1]
        Http.json(String(Base64.decode(part, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)))
    }.getOrNull()

    private fun random(bytes: Int): String = b64url(ByteArray(bytes).also { SecureRandom().nextBytes(it) })
    private fun b64url(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
}
