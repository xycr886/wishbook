package app.lavender.wishbook.ai

import android.content.Context
import app.lavender.wishbook.data.AppData
import app.lavender.wishbook.data.ChatStore
import app.lavender.wishbook.data.JsonFmt
import app.lavender.wishbook.data.YM
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

data class ModelInfo(val slug: String, val name: String)

@Serializable
data class AiPrefs(
    val model: String? = null,
    /** low / medium / high */
    val effort: String = "medium",
    /** 添加心愿后自动让 AI 重新安排 */
    val auto: Boolean = true,
    /** 对话用的人设；null 表示用默认人设 */
    val persona: String? = null,
)

enum class Busy { LOGIN, PLANNING, CHAT }

data class AiState(
    val signedIn: Boolean = false,
    val email: String? = null,
    val prefs: AiPrefs = AiPrefs(),
    val models: List<ModelInfo> = emptyList(),
    val busy: Busy? = null,
    val loginStatus: String? = null,
    /** 登录后用套餐额度发一次最小请求的结果；null 表示还没测 */
    val check: String? = null,
    val checkOk: Boolean? = null,
    val proposal: Proposal? = null,
    val message: String? = null,
    /** 正在等 AI 回复的对话 */
    val chatConv: Long? = null,
)

/** AI 功能的状态中心：登录、模型列表、规划请求。 */
class Ai private constructor(private val context: Context) {
    private val sp = context.getSharedPreferences("ai", Context.MODE_PRIVATE)
    private val auth = Auth(sp)
    /** 对话记录 */
    val chats = ChatStore.get(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    @Volatile private var loginAttempt = 0

    private val _state = MutableStateFlow(
        AiState(signedIn = auth.tokens != null, email = auth.tokens?.email, prefs = loadPrefs())
    )
    val state: StateFlow<AiState> = _state

    val ready get() = _state.value.signedIn && _state.value.busy == null

    private fun loadPrefs(): AiPrefs =
        sp.getString("prefs", null)?.let { runCatching { JsonFmt.decodeFromString(AiPrefs.serializer(), it) }.getOrNull() } ?: AiPrefs()

    fun setPrefs(f: (AiPrefs) -> AiPrefs) {
        _state.update { it.copy(prefs = f(it.prefs)) }
        sp.edit().putString("prefs", JsonFmt.encodeToString(AiPrefs.serializer(), _state.value.prefs)).apply()
    }

    private fun say(msg: String?) = _state.update { it.copy(message = msg) }
    fun consumeMessage() = _state.update { it.copy(message = null) }

    private fun fail(e: Throwable) {
        if (e is CancellationException) return
        if (e is AiError && e.needLogin) _state.update { it.copy(signedIn = false, email = null) }
        say(e.message ?: "出错了：${e.javaClass.simpleName}")
    }

    // ───────────── 登录 ─────────────

    fun login(openBrowser: (String) -> Unit) {
        if (_state.value.busy != null) return
        val attempt = ++loginAttempt
        _state.update { it.copy(busy = Busy.LOGIN, loginStatus = "正在打开浏览器…") }
        LoginKeepAlive.start(context)
        job = scope.launch {
            try {
                val t = auth.login(openBrowser = { openBrowser(it) }) { stage ->
                    _state.update { if (attempt == loginAttempt && it.busy == Busy.LOGIN) it.copy(loginStatus = stage) else it }
                }
                if (attempt != loginAttempt) return@launch
                _state.update { it.copy(signedIn = true, email = t.email, loginStatus = null) }
                say("已登录 ChatGPT")
                // 登录成功不等于套餐额度可用：再发一次最小的 Responses 请求确认
                scope.launch { if (fetchModels()) runCheck() }
            } catch (e: Throwable) {
                if (attempt == loginAttempt && e !is CancellationException) {
                    _state.update { it.copy(loginStatus = "${it.loginStatus.orEmpty()}\n${e.message ?: "登录失败"}") }
                    fail(e)
                }
            } finally {
                LoginKeepAlive.stop(context)
                if (attempt == loginAttempt) _state.update { it.copy(busy = null) }
            }
        }
    }

    fun cancel() {
        loginAttempt++
        auth.abortLogin()
        job?.cancel()
        LoginKeepAlive.stop(context)
        _state.update { it.copy(busy = null, loginStatus = null, chatConv = null) }
    }

    fun logout() {
        cancel()
        scope.launch {
            auth.logout()
            _state.update { it.copy(signedIn = false, email = null, models = emptyList(), check = null, checkOk = null) }
        }
    }

    // ───────────── 模型 ─────────────

    fun loadModels() {
        scope.launch { fetchModels() }
    }

    /** 拉取模型列表；成功返回 true */
    private suspend fun fetchModels(): Boolean {
            try {
                val list = withContext(Dispatchers.IO) {
                    val c = Http.open("${Siwc.API}/models", headers = mapOf("Authorization" to "Bearer ${auth.accessToken()}"))
                    val body = Http.text(c)
                    if (c.responseCode !in 200..299) throw apiError(c.responseCode, body)
                    (Http.json(body)?.get("models") as? JsonArray).orEmpty()
                        .filterIsInstance<JsonObject>()
                        .filter { it.str("visibility") == "list" }
                        .mapNotNull { m -> m.str("slug")?.let { ModelInfo(it, m.str("display_name") ?: it) } }
                }
                _state.update { it.copy(models = list) }
                val chosen = _state.value.prefs.model
                if (list.isNotEmpty() && list.none { it.slug == chosen }) {
                    // 默认用 Terra 系列（便宜、日常够用）；服务端列表的顺序即推荐顺序
                    val def = list.firstOrNull { "terra" in it.slug.lowercase() } ?: list.first()
                    setPrefs { it.copy(model = def.slug) }
                }
                return list.isNotEmpty()
            } catch (e: Throwable) {
                fail(e)
                return false
            }
    }

    // ───────────── 连接测试 ─────────────

    fun testConnection() {
        if (!_state.value.signedIn) return
        scope.launch {
            if (_state.value.prefs.model == null && !fetchModels()) return@launch
            runCheck()
        }
    }

    /** 用套餐权限发一次最小的 Responses 请求 */
    private suspend fun runCheck() {
        val model = _state.value.prefs.model ?: return
        _state.update { it.copy(check = "正在测试 AI 连接…", checkOk = null) }
        try {
            val body = buildJsonObject {
                put("model", model)
                put("store", false)
                put("stream", true)
                putJsonArray("input") { addJsonObject { put("role", "user"); put("content", "只回复两个字母：OK") } }
            }
            val response = respond(body)
            val text = (response["output"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                .flatMap { (it["content"] as? JsonArray).orEmpty() }.filterIsInstance<JsonObject>()
                .mapNotNull { it.str("text") }.joinToString("").trim().take(40)
            val name = _state.value.models.firstOrNull { it.slug == model }?.name ?: model
            _state.update { it.copy(check = "AI 连接正常 · $name" + (if (text.isNotEmpty()) " 回复「$text」" else ""), checkOk = true) }
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            // 测试失败只显示原因，不把用户踢出登录（登录本身已经成功）
            _state.update { it.copy(check = "AI 连接失败：${e.message ?: e.javaClass.simpleName}", checkOk = false) }
        }
    }

    // ───────────── 规划 ─────────────

    fun plan(data: AppData, request: String? = null, newItemId: Long? = null) {
        val s = _state.value
        if (!s.signedIn || s.busy != null) return
        val model = s.prefs.model
        if (model == null) {
            loadModels(); say("还没拿到模型列表，稍等再试"); return
        }
        _state.update { it.copy(busy = Busy.PLANNING) }
        job = scope.launch {
            try {
                val now = YM.now()
                val ctx = Planner.context(data, now, request, newItemId)
                val response = respondWithFallback(model, ctx, s.prefs.effort)
                val (summary, changes) = Planner.parse(response)
                val after = Planner.apply(data, changes, now)
                val p = Proposal(summary, changes, data, after)
                if (p.effective.isEmpty()) say(summary.ifBlank { "AI 觉得现在的安排不用改" })
                else _state.update { it.copy(proposal = p) }
            } catch (e: Throwable) {
                fail(e)
            } finally {
                _state.update { it.copy(busy = null) }
            }
        }
    }

    fun dismissProposal() = _state.update { it.copy(proposal = null) }

    // ───────────── 对话 ─────────────

    /**
     * 发一条消息。convId 为 null 时新建对话。返回实际用的对话 id；没发出去返回 null。
     * data 是发送时的最新数据，作为快照给 AI，不进对话历史。
     */
    fun chatSend(convId: Long?, text: String, data: AppData): Long? {
        val s = _state.value
        val msg = text.trim()
        if (!s.signedIn || s.busy != null || msg.isEmpty()) return null
        val model = s.prefs.model
        if (model == null) {
            loadModels(); say("还没拿到模型列表，稍等再试"); return null
        }
        val now = System.currentTimeMillis()
        var cid = convId
        chats.update { b ->
            var book = b
            if (cid == null || b.conv(cid!!) == null) {
                val (nb, nid) = b.newConversation(msg, now); book = nb; cid = nid
            }
            book.addMessage(cid!!, "user", msg, now = now)
        }
        val id = cid!!
        _state.update { it.copy(busy = Busy.CHAT, chatConv = id) }
        job = scope.launch {
            try {
                var conv = chats.state.value.conv(id) ?: return@launch
                // 历史太长时先把较早的部分压成摘要；压缩失败不影响这次回复
                if (ChatAi.needsCompaction(conv)) {
                    try {
                        val summary = ChatAi.summaryText(respond(ChatAi.compactionBody(model, conv, data)))
                        if (summary.isNotBlank()) chats.update { b -> b.update(id) { ChatAi.applyCompaction(it, summary) } }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                    }
                    conv = chats.state.value.conv(id) ?: return@launch
                }
                val input = ChatAi.input(conv, data, s.prefs.persona ?: ChatAi.DEFAULT_PERSONA, YM.now())
                val (reply, actions) = ChatAi.parse(respondWithFallback { drop -> ChatAi.requestBody(model, input, s.prefs.effort, drop) })
                val shown = reply.ifBlank { "整理了下面这些修改，你看看要不要：" }
                chats.update { it.addMessage(id, "assistant", shown, actions, System.currentTimeMillis()) }
            } catch (e: Throwable) {
                if (e is CancellationException) return@launch
                chats.update { it.addMessage(id, "error", e.message ?: "出错了：${e.javaClass.simpleName}", now = System.currentTimeMillis()) }
                if (e is AiError && e.needLogin) fail(e)
            } finally {
                _state.update { if (it.busy == Busy.CHAT) it.copy(busy = null, chatConv = null) else it }
            }
        }
        return id
    }

    /** 模型不支持某个可选参数时，去掉它再试（最多两次） */
    private suspend fun respondWithFallback(model: String, ctx: String, effort: String): JsonObject =
        respondWithFallback { drop -> Planner.requestBody(model, ctx, effort, drop) }

    private suspend fun respondWithFallback(build: (Set<String>) -> JsonObject): JsonObject {
        val drop = mutableSetOf<String>()
        repeat(3) {
            try {
                return respond(build(drop))
            } catch (e: AiError) {
                val p = e.param?.substringBefore('.') ?: throw e
                if (p !in setOf("reasoning", "tool_choice") || p in drop) throw e
                drop += p
            }
        }
        throw AiError("模型不支持需要的参数，换一个模型试试")
    }

    /** 调用 Responses API（流式），返回 response.completed 里的完整 response 对象 */
    private suspend fun respond(body: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        val c = Http.open(
            "${Siwc.API}/responses", "POST",
            headers = mapOf("Authorization" to "Bearer ${auth.accessToken()}", "Accept" to "text/event-stream"),
            body = body.toString(),
        )
        if (c.responseCode !in 200..299) throw apiError(c.responseCode, Http.text(c))
        var result: JsonObject? = null
        c.inputStream.bufferedReader().use { r ->
            while (true) {
                ensureActive()
                val line = r.readLine() ?: break
                if (!line.startsWith("data:")) continue
                val ev = Http.json(line.removePrefix("data:").trim()) ?: continue
                when (ev.str("type")) {
                    "response.completed" -> { result = ev["response"] as? JsonObject; break }
                    "response.failed", "response.incomplete", "error" -> {
                        val err = ((ev["response"] as? JsonObject)?.get("error") ?: ev["error"]) as? JsonObject
                        throw friendlyError(0, err?.str("code") ?: ev.str("code"), err?.str("param"), err?.str("message") ?: "回复没有完成")
                    }
                }
            }
        }
        c.disconnect()
        result ?: throw AiError("回复中断了，请再试一次")
    }

    companion object {
        @Volatile private var inst: Ai? = null
        fun get(c: Context): Ai = inst ?: synchronized(this) { inst ?: Ai(c.applicationContext).also { inst = it } }
    }
}
