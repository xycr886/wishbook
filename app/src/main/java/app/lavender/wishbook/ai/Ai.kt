package app.lavender.wishbook.ai

import android.content.Context
import app.lavender.wishbook.data.AppData
import app.lavender.wishbook.data.ChatStore
import app.lavender.wishbook.data.JsonFmt
import app.lavender.wishbook.data.YM
import kotlinx.coroutines.*
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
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

/** 某个月的 AI 点评（缓存，一个月自动生成一次） */
@Serializable
data class MonthComment(val month: Int, val text: String, val at: Long)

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
    /** AI 正在生成的文字（边生成边显示） */
    val streaming: String? = null,
    /** 已有的月度点评，按月份 */
    val comments: Map<Int, MonthComment> = emptyMap(),
    /** 正在生成点评的月份 */
    val commenting: Int? = null,
    val commentStream: String? = null,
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
        AiState(signedIn = auth.tokens != null, email = auth.tokens?.email, prefs = loadPrefs(), comments = loadComments())
    )
    val state: StateFlow<AiState> = _state

    val ready get() = _state.value.signedIn && _state.value.busy == null

    private fun loadPrefs(): AiPrefs =
        sp.getString("prefs", null)?.let { runCatching { JsonFmt.decodeFromString(AiPrefs.serializer(), it) }.getOrNull() } ?: AiPrefs()

    fun setPrefs(f: (AiPrefs) -> AiPrefs) {
        _state.update { it.copy(prefs = f(it.prefs)) }
        sp.edit().putString("prefs", JsonFmt.encodeToString(AiPrefs.serializer(), _state.value.prefs)).apply()
    }

    private fun loadComments(): Map<Int, MonthComment> =
        sp.getString("comments", null)?.let {
            runCatching { JsonFmt.decodeFromString(ListSerializer(MonthComment.serializer()), it) }.getOrNull()
        }.orEmpty().associateBy { it.month }

    // ───────────── 本月点评 ─────────────

    private var commentJob: Job? = null
    /** 这次打开 App 已经自动试过的月份，失败了也不反复自动重试 */
    private val autoTried = mutableSetOf<Int>()

    /** 自动点评：只在还没有点评、这次启动还没试过时生成 */
    fun autoComment(data: AppData, month: Int) {
        val s = _state.value
        if (!s.signedIn || s.prefs.model == null || month in s.comments || month in autoTried) return
        if (data.items.isEmpty()) return
        autoTried += month
        comment(data, month, quiet = true)
    }

    /** 生成（或重新生成）某个月的点评。不占用 busy，可以和安排、对话同时进行。 */
    fun comment(data: AppData, month: Int, quiet: Boolean = false) {
        val s = _state.value
        if (!s.signedIn || s.commenting != null) return
        val model = s.prefs.model ?: run { loadModels(); if (!quiet) say("还没拿到模型列表，稍等再试"); return }
        _state.update { it.copy(commenting = month, commentStream = null) }
        commentJob = scope.launch {
            try {
                val persona = s.prefs.persona ?: ChatAi.DEFAULT_PERSONA
                val onDelta: (String) -> Unit = { d -> _state.update { it.copy(commentStream = (it.commentStream ?: "") + d) } }
                val text = ChatAi.summaryText(respondWithFallback(onDelta) { drop ->
                    _state.update { it.copy(commentStream = null) }
                    val body = ChatAi.commentBody(model, data, persona, YM.now(), month)
                    if ("reasoning" in drop) JsonObject(body - "reasoning") else body
                })
                if (text.isNotBlank()) {
                    val c = MonthComment(month, text, System.currentTimeMillis())
                    _state.update { it.copy(comments = it.comments + (month to c)) }
                    // 只留最近 24 个月的
                    val keep = _state.value.comments.values.sortedByDescending { it.month }.take(24)
                    sp.edit().putString("comments", JsonFmt.encodeToString(ListSerializer(MonthComment.serializer()), keep)).apply()
                }
            } catch (e: Throwable) {
                if (e is CancellationException) return@launch
                if (e is AiError && e.needLogin) fail(e) else if (!quiet) fail(e)
            } finally {
                _state.update { it.copy(commenting = null, commentStream = null) }
            }
        }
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
        _state.update { it.copy(busy = null, loginStatus = null, chatConv = null, streaming = null) }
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
    fun chatSend(convId: Long?, text: String, data: AppData, image: ByteArray? = null): Long? {
        val s = _state.value
        val msg = text.trim()
        if (!s.signedIn || s.busy != null || (msg.isEmpty() && image == null)) return null
        val model = s.prefs.model
        if (model == null) {
            loadModels(); say("还没拿到模型列表，稍等再试"); return null
        }
        val now = System.currentTimeMillis()
        // 图片存进应用私有目录，对话记录里只记文件名
        val imageName = image?.let { bytes ->
            runCatching {
                val dir = File(context.filesDir, ChatStore.IMAGES).apply { mkdirs() }
                "img_$now.jpg".also { File(dir, it).writeBytes(bytes) }
            }.getOrNull()
        }
        var cid = convId
        chats.update { b ->
            var book = b
            if (cid == null || b.conv(cid!!) == null) {
                val (nb, nid) = b.newConversation(msg.ifEmpty { "看图记心愿" }, now); book = nb; cid = nid
            }
            book.addMessage(cid!!, "user", msg, now = now, image = imageName)
        }
        val id = cid!!
        _state.update { it.copy(busy = Busy.CHAT, chatConv = id, streaming = null) }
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
                val input = withContext(Dispatchers.IO) {
                    ChatAi.input(conv, data, s.prefs.persona ?: ChatAi.DEFAULT_PERSONA, YM.now(), ::imageDataUrl)
                }
                val onDelta: (String) -> Unit = { d -> _state.update { it.copy(streaming = (it.streaming ?: "") + d) } }
                val (reply, actions) = ChatAi.parse(respondWithFallback(onDelta) { drop ->
                    _state.update { it.copy(streaming = null) }   // 重试时清掉上一次的半截
                    ChatAi.requestBody(model, input, s.prefs.effort, drop)
                })
                val shown = reply.ifBlank { "整理了下面这些修改，你看看要不要：" }
                chats.update { it.addMessage(id, "assistant", shown, actions, System.currentTimeMillis()) }
            } catch (e: Throwable) {
                if (e is CancellationException) return@launch
                var text = e.message ?: "出错了：${e.javaClass.simpleName}"
                // 走套餐额度时不一定每个模型都能看图
                if (imageName != null && e is AiError && !e.needLogin) text += "\n（这次带了图片，可能是当前模型不支持识图，可以在设置里换个模型再试）"
                chats.update { it.addMessage(id, "error", text, now = System.currentTimeMillis()) }
                if (e is AiError && e.needLogin) fail(e)
            } finally {
                _state.update { if (it.busy == Busy.CHAT) it.copy(busy = null, chatConv = null, streaming = null) else it }
            }
        }
        return id
    }

    /** 对话图片文件 → data URL */
    private fun imageDataUrl(name: String): String? = runCatching {
        val f = File(File(context.filesDir, ChatStore.IMAGES), name)
        "data:image/jpeg;base64," + android.util.Base64.encodeToString(f.readBytes(), android.util.Base64.NO_WRAP)
    }.getOrNull()

    /** 对话图片文件，给界面显示用 */
    fun imageFile(name: String) = File(File(context.filesDir, ChatStore.IMAGES), name)

    /** 删除对话，连同它的图片 */
    fun deleteChat(id: Long) {
        chats.state.value.conv(id)?.messages?.mapNotNull { it.image }?.forEach { runCatching { imageFile(it).delete() } }
        chats.update { it.delete(id) }
    }

    /** 模型不支持某个可选参数时，去掉它再试（最多两次） */
    private suspend fun respondWithFallback(model: String, ctx: String, effort: String): JsonObject =
        respondWithFallback(null) { drop -> Planner.requestBody(model, ctx, effort, drop) }

    private suspend fun respondWithFallback(onDelta: ((String) -> Unit)? = null, build: (Set<String>) -> JsonObject): JsonObject {
        val drop = mutableSetOf<String>()
        repeat(3) {
            try {
                return respond(build(drop), onDelta)
            } catch (e: AiError) {
                val p = e.param?.substringBefore('.') ?: throw e
                if (p !in setOf("reasoning", "tool_choice") || p in drop) throw e
                drop += p
            }
        }
        throw AiError("模型不支持需要的参数，换一个模型试试")
    }

    /** 调用 Responses API（流式），返回 response.completed 里的完整 response 对象 */
    private suspend fun respond(body: JsonObject, onDelta: ((String) -> Unit)? = null): JsonObject = withContext(Dispatchers.IO) {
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
                    "response.output_text.delta" -> ev.str("delta")?.let { onDelta?.invoke(it) }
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
