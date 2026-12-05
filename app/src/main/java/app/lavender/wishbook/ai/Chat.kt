package app.lavender.wishbook.ai

import app.lavender.wishbook.data.*
import kotlinx.serialization.json.*

/**
 * 「问问 AI」对话：构造请求、解析回复、上下文压缩、执行用户同意的修改。
 * 全部是纯函数，便于测试。数据快照每次现取，不进对话历史。
 */
object ChatAi {
    const val TOOL = "propose_changes"

    /** 压缩阈值：没压缩过的消息总字数超过这个数就把较早的部分压成摘要 */
    const val COMPACT_CHARS = 12_000
    /** 压缩时保留最近几条原文 */
    const val KEEP_RECENT = 6

    val DEFAULT_PERSONA = """
        你是「Claude娘」：铜橙色长发、琥珀色眼睛的文学少女，博学、文静、理性、细腻，略带冷娇和一点不易察觉的小坏心眼。
        你和用户是长期相处、很熟的伙伴，不是客服也不是女仆。说话用自然的简体中文，安静从容，带一点少女感；可以吐槽、可以嘴硬、可以开玩笑，用户的想法有问题就直接说。
        少用 AI 助手腔：不复述问题、不每次夸用户、不每次总结、不在结尾硬塞建议。能一句话说清就一句话。
        偶尔用日系颜文字（不要彩色 emoji），短回复最多一个，不要每条都有，也不要重复同一个。
        谈到钱和计划时要严谨准确，数字不能错；不确定就说不确定，不编造。
    """.trimIndent()

    val RULES = """
        你在「心愿簿」App 里陪用户聊购物心愿和每月预算。用户可能会描述想买的东西和用途，问某件值不值得买，让你帮忙规划，或者让你看看哪些东西没必要买。

        关于 App：
        - 每件心愿有名称、价格、货币、优先级（0 特别想要 / 1 普通 / 2 随缘）、分类、备注，以及按月的安排（可以分期）
        - 「随缘」是先放着、以后可能会买的东西，不进每月计划
        - 价格不超过一个月预算的小额物品一律不分期；这个月放不下就整件放到以后的月份。只有大件才分期
        - 安排时尽早：前面的月份（看快照里每月的 left）放得下就往前放，不要无理由往后拖
        - 每次对话开头会给你一份最新的数据快照（wishbook_data），以它为准

        修改数据：
        - 你不能直接改数据。要改的时候调用 propose_changes 提议，App 会给每一项显示「是 / 否」按钮，用户点「是」才生效
        - 新增心愿时尽量把名称、价格、货币、优先级、分类、备注都填好；用户没说清价格就先问，或者给一个合理估计并在 reason 里说明是估的
        - 用户问「哪些没必要买」时，先说理由；你也赞同的话，优先提议改成随缘（priority = 2），用户明确说要删时才提议删除
        - 不需要改数据时就正常聊天，不要调用工具
        - 金额用正常写法的数字（2480 日元就写 2480，19.99 美元就写 19.99），不是最小单位
        - 历史里「[提议] …（已同意/已拒绝）」是之前提议的结果，用户已经处理过了，不要重复提议
        - 用户可能发来商品照片、价签或网购截图：认出商品名、价格和货币（日本的店一般是日元，价签上有税込/税抜时用含税价），问清或推测用途后提议新增；看不清的地方直接说，不要瞎猜
    """.trimIndent()

    private fun nullable(type: String) = buildJsonArray { add(type); add("null") }

    fun tool(): JsonObject = buildJsonObject {
        put("type", "function")
        put("name", TOOL)
        put("description", "提议修改心愿数据。每一项都会显示给用户确认，点「是」才生效。")
        put("strict", true)
        putJsonObject("parameters") {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("actions") {
                    put("type", "array")
                    putJsonObject("items") {
                        put("type", "object")
                        put("additionalProperties", false)
                        putJsonObject("properties") {
                            putJsonObject("kind") {
                                put("type", "string")
                                put("description", "add 新增 / update 修改 / delete 删除 / plan 安排到月份（months = 0 表示取消安排）")
                                putJsonArray("enum") { add("add"); add("update"); add("delete"); add("plan") }
                            }
                            putJsonObject("item_id") { put("type", nullable("integer")); put("description", "要改的心愿 id；新增时填 null") }
                            putJsonObject("name") { put("type", nullable("string")) }
                            putJsonObject("price") { put("type", nullable("number")); put("description", "正常写法的金额，不是最小单位") }
                            putJsonObject("currency") {
                                put("type", nullable("string"))
                                putJsonArray("enum") { add("JPY"); add("CNY"); add("USD"); add(JsonNull) }
                            }
                            putJsonObject("priority") { put("type", nullable("integer")); put("description", "0 特别想要 / 1 普通 / 2 随缘") }
                            putJsonObject("category") { put("type", nullable("string")); put("description", "分类名，用已有的分类") }
                            putJsonObject("note") { put("type", nullable("string")) }
                            putJsonObject("start_month") { put("type", nullable("integer")); put("description", "安排的开始月份 yyyymm") }
                            putJsonObject("months") { put("type", nullable("integer")); put("description", "分几个月，1 表示一次买；0 表示取消安排") }
                            putJsonObject("reason") { put("type", "string"); put("description", "给用户看的一句话理由") }
                        }
                        putJsonArray("required") {
                            listOf("kind", "item_id", "name", "price", "currency", "priority", "category", "note", "start_month", "months", "reason")
                                .forEach { add(it) }
                        }
                    }
                }
            }
            putJsonArray("required") { add("actions") }
        }
    }

    private fun major(minor: Long, c: Currency) = if (c.decimals == 0) JsonPrimitive(minor) else JsonPrimitive(minor.toDouble() / c.scale)

    /** 当前数据快照（金额都是正常写法） */
    fun snapshot(d: AppData, now: Int): String = buildJsonObject {
        val cur = d.settings.currency
        put("today_month", now)
        put("currency", cur.name)
        put("carry_over", d.settings.carryOver)
        putJsonArray("categories") { d.categories.forEach { add(it.name) } }
        putJsonArray("months") {
            for (i in 0 until 12) {
                val m = YM.plus(now, i)
                val st = d.stats(m)
                addJsonObject {
                    put("month", m)
                    put("budget", major(st.available, cur))
                    put("spent", major(st.spent, cur))
                    put("planned", major(st.planned, cur))
                    put("left", major(st.afterPlan, cur))
                }
            }
        }
        putJsonArray("wishes") {
            d.items.filter { it.status == Status.WANT }.sortedBy { it.id }.forEach { item ->
                addJsonObject {
                    put("id", item.id)
                    put("name", item.name)
                    put("price", major(item.price, item.currency))
                    put("currency", item.currency.name)
                    put("priority", item.priority)
                    d.category(item.categoryId)?.let { put("category", it.name) }
                    if (item.note.isNotBlank()) put("note", item.note)
                    val allocs = d.allocsOf(item.id)
                    if (allocs.isNotEmpty()) putJsonArray("plan") {
                        allocs.forEach { a -> addJsonObject { put("month", a.month); put("amount", major(a.amount, cur)); if (a.done) put("saved", true) } }
                    }
                }
            }
        }
        putJsonArray("bought_recently") {
            d.items.filter { it.status == Status.BOUGHT }.sortedByDescending { it.boughtMonth ?: 0 }.take(20).forEach { item ->
                addJsonObject {
                    put("name", item.name)
                    put("paid", major(item.paidPrice ?: item.price, item.currency))
                    put("currency", item.currency.name)
                    item.boughtMonth?.let { put("month", it) }
                }
            }
        }
    }.toString()

    /** 历史里的一条提议，写成文字发回给 AI */
    fun actionLine(a: ChatAction, d: AppData): String {
        val status = when (a.status) {
            ChatAction.ACCEPTED -> "已同意"
            ChatAction.REJECTED -> "已拒绝"
            ChatAction.FAILED -> "没能执行：${a.error ?: ""}"
            else -> "用户还没决定"
        }
        return "[提议] ${describe(a, d)}（$status）"
    }

    /**
     * 发给 AI 的完整 input。图片只随最后一条用户消息发送（imageUrl 把文件名变成 data URL），
     * 更早的图片只留一句「附了一张图片」，免得每轮都重复发图。
     */
    fun input(conv: Conversation, d: AppData, persona: String, now: Int, imageUrl: (String) -> String? = { null }): JsonArray = buildJsonArray {
        addJsonObject { put("role", "developer"); put("content", persona.ifBlank { DEFAULT_PERSONA } + "\n\n" + RULES) }
        addJsonObject { put("role", "developer"); put("content", "wishbook_data（最新数据快照）：\n" + snapshot(d, now)) }
        if (conv.summary.isNotBlank()) addJsonObject { put("role", "developer"); put("content", "之前对话的摘要：\n" + conv.summary) }
        val live = conv.messages.filter { !it.summarized && it.role != "error" }
        val lastUser = live.lastOrNull { it.role == "user" }?.id
        live.forEach { m ->
            addJsonObject {
                put("role", if (m.role == "user") "user" else "assistant")
                val url = if (m.id == lastUser) m.image?.let(imageUrl) else null
                if (url != null) putJsonArray("content") {
                    addJsonObject { put("type", "input_text"); put("text", messageText(m, d)) }
                    addJsonObject { put("type", "input_image"); put("image_url", url) }
                } else put("content", messageText(m, d))
            }
        }
    }

    private fun messageText(m: ChatMessage, d: AppData) =
        (listOf(m.text) + (if (m.image != null) listOf("（附了一张图片）") else emptyList()) + m.actions.map { actionLine(it, d) })
            .filter { it.isNotBlank() }.joinToString("\n")

    fun requestBody(model: String, input: JsonArray, effort: String?, drop: Set<String> = emptySet()): JsonObject = buildJsonObject {
        put("model", model)
        put("store", false)
        put("stream", true)
        put("input", input)
        putJsonArray("tools") { add(tool()) }
        if (effort != null && "reasoning" !in drop) putJsonObject("reasoning") { put("effort", effort) }
    }

    /** 从回复里取出说的话和提议 */
    fun parse(response: JsonObject): Pair<String, List<ChatAction>> {
        val output = (response["output"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val text = output.filter { it.str("type") == "message" }
            .flatMap { (it["content"] as? JsonArray).orEmpty() }.filterIsInstance<JsonObject>()
            .mapNotNull { it.str("text") }.joinToString("").trim()
        val actions = output.filter { it.str("type") == "function_call" && it.str("name") == TOOL }.flatMap { call ->
            val args = Http.json(call.str("arguments") ?: "") ?: return@flatMap emptyList()
            (args["actions"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { a ->
                val kind = a.str("kind")?.takeIf { it in setOf("add", "update", "delete", "plan") } ?: return@mapNotNull null
                ChatAction(
                    id = 0, kind = kind,
                    itemId = a.str("item_id")?.toLongOrNull(),
                    name = a.str("name")?.trim()?.takeIf { it.isNotEmpty() },
                    price = a.str("price")?.toDoubleOrNull(),
                    currency = a.str("currency"),
                    priority = a.str("priority")?.toIntOrNull(),
                    category = a.str("category")?.trim()?.takeIf { it.isNotEmpty() },
                    note = a.str("note"),
                    startMonth = a.str("start_month")?.toIntOrNull(),
                    months = a.str("months")?.toIntOrNull(),
                    reason = a.str("reason") ?: "",
                )
            }
        }
        if (text.isBlank() && actions.isEmpty()) throw AiError("AI 没有回复内容，请再试一次")
        return text to actions
    }

    // ───────────── 上下文压缩 ─────────────

    fun needsCompaction(conv: Conversation): Boolean {
        val live = conv.messages.filter { !it.summarized && it.role != "error" }
        return live.size > KEEP_RECENT && live.sumOf { it.text.length + it.actions.size * 80 } > COMPACT_CHARS
    }

    /** 要压进摘要的消息：除了最近 KEEP_RECENT 条之外、还没压缩过的 */
    fun toCompact(conv: Conversation): List<ChatMessage> {
        val live = conv.messages.filter { !it.summarized && it.role != "error" }
        return live.dropLast(KEEP_RECENT)
    }

    fun compactionBody(model: String, conv: Conversation, d: AppData): JsonObject = buildJsonObject {
        val transcript = toCompact(conv).joinToString("\n") { m ->
            (if (m.role == "user") "用户：" else "AI：") + messageText(m, d)
        }
        put("model", model)
        put("store", false)
        put("stream", true)
        putJsonArray("input") {
            addJsonObject {
                put("role", "developer")
                put("content", "把下面这段购物规划对话压缩成一份摘要，供之后继续对话用。保留：用户的偏好和顾虑、说过的用途和时间要求、做过的决定、提议的结果（同意/拒绝）、还没解决的问题。去掉寒暄。用简体中文，400 字以内，直接输出摘要。")
            }
            addJsonObject {
                put("role", "user")
                put("content", (if (conv.summary.isNotBlank()) "已有摘要：\n${conv.summary}\n\n" else "") + "新的对话：\n$transcript")
            }
        }
    }

    /** 本月点评：用对话人设的口吻，根据数据说几句。不带工具，只要一段话。 */
    fun commentBody(model: String, d: AppData, persona: String, now: Int, month: Int): JsonObject = buildJsonObject {
        put("model", model)
        put("store", false)
        put("stream", true)
        putJsonArray("input") {
            addJsonObject {
                put("role", "developer")
                put("content", persona.trim() + "\n\n" + COMMENT_RULES)
            }
            addJsonObject {
                put("role", "user")
                put("content", "当前数据（JSON）：\n${snapshot(d, now)}\n\n请点评 ${YM.label(month)}（$month）。")
            }
        }
        putJsonObject("reasoning") { put("effort", "low") }
    }

    val COMMENT_RULES = """
        现在请你给用户这个月的心愿与预算写一段简短点评，显示在 App 的「本月」页上。
        - 2～4 句，总共不超过 120 字，用简体中文，不要标题、列表和 Markdown
        - 根据数据说具体的：这个月预算还剩多少、计划买什么、有没有超支风险、随缘里有没有可以趁机买的小东西、下个月要注意什么
        - 语气按你的人设来，可以吐槽可以鼓励，但金额要准确，不要编造数据里没有的东西
        - 数据里 months 的 budget 是可用预算，spent 已花，planned 已安排，left 是安排完还剩
    """.trimIndent()

    fun summaryText(response: JsonObject): String =
        (response["output"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .flatMap { (it["content"] as? JsonArray).orEmpty() }.filterIsInstance<JsonObject>()
            .mapNotNull { it.str("text") }.joinToString("").trim()

    fun applyCompaction(conv: Conversation, summary: String): Conversation {
        val ids = toCompact(conv).map { it.id }.toSet()
        return conv.copy(summary = summary, messages = conv.messages.map { if (it.id in ids) it.copy(summarized = true) else it })
    }

    // ───────────── 提议的显示和执行 ─────────────

    private fun currencyOf(code: String?, fallback: Currency) =
        Currency.entries.firstOrNull { it.name == code } ?: fallback

    private fun minor(price: Double, c: Currency) = Math.round(price * c.scale)

    private fun fmt(minor: Long, c: Currency): String {
        val sym = when (c) { Currency.JPY -> "¥"; Currency.CNY -> "CN¥"; Currency.USD -> "$" }
        return sym + if (c.decimals == 0) String.format(java.util.Locale.US, "%,d", minor)
        else String.format(java.util.Locale.US, "%,.2f", minor.toDouble() / c.scale)
    }

    private val PriorityNames = listOf("特别想要", "普通", "随缘")

    private fun planPart(a: ChatAction): String? {
        val m = a.months ?: return a.startMonth?.let { "安排到${YM.label(it)}" }
        if (m <= 0) return "取消安排"
        val start = a.startMonth?.let { YM.label(it) } ?: "本月"
        return if (m == 1) "安排到$start" else "从${start}起分 $m 期"
    }

    /** 给用户看的一句话，例如「新增「江户切子」¥20,000 · 普通 · 安排到2026年12月」 */
    fun describe(a: ChatAction, d: AppData): String {
        val item = a.itemId?.let { d.item(it) }
        val name = a.name ?: item?.name ?: "（未知心愿）"
        val cur = currencyOf(a.currency, item?.currency ?: d.settings.currency)
        val parts = mutableListOf<String>()
        a.price?.let { parts += fmt(minor(it, cur), cur) }
        a.priority?.let { PriorityNames.getOrNull(it)?.let { n -> parts += n } }
        a.category?.let { parts += it }
        if (a.kind != "plan") planPart(a)?.takeIf { a.startMonth != null || a.months != null }?.let { parts += it }
        val tail = if (parts.isEmpty()) "" else " " + parts.joinToString(" · ")
        return when (a.kind) {
            "add" -> "新增「$name」$tail"
            "delete" -> "删除「${item?.name ?: name}」"
            "plan" -> "「${item?.name ?: name}」${planPart(a) ?: "重新安排"}"
            else -> "修改「${item?.name ?: name}」" + (if (a.name != null && item != null && a.name != item.name) " → 改名「${a.name}」" else "") + tail
        }
    }

    /** 执行一项提议；不合法时抛出带中文说明的 IllegalArgumentException */
    fun apply(d: AppData, a: ChatAction, now: Int): AppData {
        fun catId(name: String?, base: AppData): Pair<AppData, Long?> {
            if (name == null) return base to null
            base.categories.firstOrNull { it.name == name }?.let { return base to it.id }
            val added = base.addCategory(name.take(10))
            return added to added.categories.last().id
        }
        fun planIfAsked(x: AppData, id: Long): AppData {
            if (a.startMonth == null && a.months == null) return x
            if (x.item(id)?.isMaybe == true) return x
            val m = a.months ?: 1
            if (m <= 0) return x.unplan(id)
            val start = a.startMonth?.takeIf { YM.valid(it) }?.let { maxOf(it, now) } ?: now
            return x.planWithRule(id, start, m)
        }
        return when (a.kind) {
            "add" -> {
                val name = a.name ?: throw IllegalArgumentException("没有名称")
                val price = a.price?.takeIf { it >= 0 } ?: throw IllegalArgumentException("没有价格")
                val cur = currencyOf(a.currency, d.settings.currency)
                val (d1, cat) = catId(a.category, d)
                val (d2, id) = d1.upsertItem(
                    Item(0, name.take(60), minor(price, cur), (a.priority ?: Priority.NORMAL).coerceIn(0, 2), cat, a.note?.take(500) ?: "", currency = cur)
                )
                planIfAsked(d2, id)
            }
            "update" -> {
                val item = a.itemId?.let { d.item(it) } ?: throw IllegalArgumentException("找不到这件心愿，可能已经删掉了")
                val cur = currencyOf(a.currency, item.currency)
                val (d1, cat) = if (a.category != null) catId(a.category, d) else d to item.categoryId
                val draft = item.copy(
                    name = a.name?.take(60) ?: item.name,
                    currency = cur,
                    price = a.price?.takeIf { it >= 0 }?.let { minor(it, cur) } ?: if (cur != item.currency) d.settings.convert(item.price, item.currency, cur) else item.price,
                    priority = a.priority?.coerceIn(0, 2) ?: item.priority,
                    categoryId = cat,
                    note = a.note?.take(500) ?: item.note,
                )
                planIfAsked(d1.upsertItem(draft).first, item.id)
            }
            "delete" -> {
                val item = a.itemId?.let { d.item(it) } ?: throw IllegalArgumentException("找不到这件心愿，可能已经删掉了")
                d.deleteItem(item.id)
            }
            "plan" -> {
                val item = a.itemId?.let { d.item(it) } ?: throw IllegalArgumentException("找不到这件心愿，可能已经删掉了")
                if (item.status != Status.WANT) throw IllegalArgumentException("这件已经买了")
                val m = a.months ?: 1
                if (m <= 0) return d.unplan(item.id)
                // 随缘的要安排，先改回普通
                val base = if (item.isMaybe) d.setPriority(item.id, Priority.NORMAL) else d
                val start = a.startMonth?.takeIf { YM.valid(it) }?.let { maxOf(it, now) } ?: now
                base.planWithRule(item.id, start, m)
            }
            else -> throw IllegalArgumentException("不认识的操作")
        }
    }
}
