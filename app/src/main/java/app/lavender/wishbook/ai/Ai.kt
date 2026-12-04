package app.lavender.wishbook.ai

import android.content.Context
import app.lavender.wishbook.data.AppData
import app.lavender.wishbook.data.JsonFmt
import app.lavender.wishbook.data.YM
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

data class ModelInfo(val slug: String, val name: String)

@Serializable
data class AiPrefs(
    val model: String? = null,
    /** low / medium / high */
    val effort: String = "medium",
    /** 添加心愿后自动让 AI 重新安排 */
    val auto: Boolean = true,
)

enum class Busy { LOGIN, PLANNING }

data class AiState(
    val signedIn: Boolean = false,
    val email: String? = null,
    val prefs: AiPrefs = AiPrefs(),
    val models: List<ModelInfo> = emptyList(),
    val busy: Busy? = null,
    val proposal: Proposal? = null,
    val message: String? = null,
)

/** AI 功能的状态中心：登录、模型列表、规划请求。 */
class Ai private constructor(context: Context) {
    private val sp = context.getSharedPreferences("ai", Context.MODE_PRIVATE)
    private val auth = Auth(sp)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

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
        _state.update { it.copy(busy = Busy.LOGIN) }
        job = scope.launch {
            try {
                val t = auth.login { openBrowser(it) }
                _state.update { it.copy(signedIn = true, email = t.email) }
                say("已登录 ChatGPT")
                loadModels()
            } catch (e: Throwable) {
                if (_state.value.busy == Busy.LOGIN) fail(e)
            } finally {
                _state.update { it.copy(busy = null) }
            }
        }
    }

    fun cancel() {
        auth.abortLogin()
        job?.cancel()
        _state.update { it.copy(busy = null) }
    }

    fun logout() {
        cancel()
        scope.launch {
            auth.logout()
            _state.update { it.copy(signedIn = false, email = null, models = emptyList()) }
        }
    }

    // ───────────── 模型 ─────────────

    fun loadModels() {
        scope.launch {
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
            } catch (e: Throwable) {
                fail(e)
            }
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

    /** 模型不支持某个可选参数时，去掉它再试（最多两次） */
    private suspend fun respondWithFallback(model: String, ctx: String, effort: String): JsonObject {
        val drop = mutableSetOf<String>()
        repeat(3) {
            try {
                return respond(Planner.requestBody(model, ctx, effort, drop))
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
