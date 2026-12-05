package app.lavender.wishbook.ai

import app.lavender.wishbook.data.*
import kotlinx.serialization.json.*

data class PlanChange(
    val itemId: Long,
    val action: String,
    val start: Int,
    val months: Int,
    val reason: String,
)

data class Proposal(
    val summary: String,
    val changes: List<PlanChange>,
    /** 发起请求时的数据，只用于预览；真正应用时会基于最新数据重算 */
    val before: AppData,
    val after: AppData,
) {
    /** 真正会改变安排的条目 */
    val effective: List<PlanChange>
        get() = changes.filter { c -> before.allocsOf(c.itemId) != after.allocsOf(c.itemId) }
}

/** 构造请求、解析回复、把建议应用到数据上。全部是纯函数，便于测试。 */
object Planner {
    const val TOOL = "propose_plan"
    const val HORIZON = 12

    val INSTRUCTIONS = """
        你是「心愿簿」App 里的购物预算规划助手。用户会给你每个月的预算、已经花掉的钱，以及想买的心愿清单。
        你要为清单里的每一件心愿决定：安排在哪个月买、分几个月攒，还是暂不安排。怎么排由你判断，下面是目标和参考，不是死规定。

        目标：让用户每个月都不超支，又能尽早买到想要的东西。
        - 「特别想要」一般排在「普通」前面；同一档里兼顾先来后到、价格和备注里写的用途或时间要求。
        - months 里每个月给了 budget（预算）、already_spent（已花）、planned（现有安排占用的钱）、left（按现有安排还剩多少）。你重排某件心愿时，它原来占的钱会先释放出来。
        - 每月安排的合计最好不超过该月「budget − already_spent」。carry_over 为 true 时，前面月份没用完的钱会结转到后面，超支也会从后面扣。
        - **尽早**：逐件检查现有安排，前面的月份（从 today_month 起）放得下的，就往前挪到最早放得下的月份。只有放不下、用户要求或备注写了时间时才往后放。
        - 便宜的东西这个月放不下，就整件推到下一个放得下的月份。
        - 分期只用于单月预算装不下的大件，期数够用就好。
        - saved 是已经存入的部分，你安排的是 price − saved。不要安排到 today_month 之前。
        - 现有安排已经是最早可行的就 "keep"；能提前的要用 "plan" 改到更早的 start_month。钱实在不够的可以 "clear" 并说明原因。
        - 有 user_request 时优先照它来。is_new 为 true 的是用户刚加进来的心愿。
        - maybe_later 里是用户标为「随缘」的东西，只供参考，不要安排它们，也不用为它们给 change。

        唯一的硬性限制：价格（扣除已存入）不超过开始月份单月预算的，App 一律不分期，会整件放到第一个放得下的月份。所以小额物品请直接给 months = 1。
        金额都是记账货币的最小单位整数（见 amount_unit）。

        你必须调用 propose_plan 工具，为 wishes 里的每一件心愿给出一条 change。summary 和 reason 都用简体中文，简短自然。
    """.trimIndent()

    fun tool(): JsonObject = buildJsonObject {
        put("type", "function")
        put("name", TOOL)
        put("description", "提交每件心愿的安排方案。App 会先给用户预览，用户确认后才会生效。")
        put("strict", true)
        putJsonObject("parameters") {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("summary") {
                    put("type", "string")
                    put("description", "给用户看的整体说明，100 字以内")
                }
                putJsonObject("changes") {
                    put("type", "array")
                    putJsonObject("items") {
                        put("type", "object")
                        put("additionalProperties", false)
                        putJsonObject("properties") {
                            putJsonObject("item_id") { put("type", "integer") }
                            putJsonObject("action") {
                                put("type", "string")
                                putJsonArray("enum") { add("plan"); add("clear"); add("keep") }
                            }
                            putJsonObject("start_month") {
                                put("type", "integer")
                                put("description", "开始月份 yyyymm，action 为 plan 时有效，否则填 0")
                            }
                            putJsonObject("months") {
                                put("type", "integer")
                                put("description", "分几个月（1~24），action 为 plan 时有效，否则填 0")
                            }
                            putJsonObject("reason") { put("type", "string") }
                        }
                        putJsonArray("required") {
                            add("item_id"); add("action"); add("start_month"); add("months"); add("reason")
                        }
                    }
                }
            }
            putJsonArray("required") { add("summary"); add("changes") }
        }
    }

    /** 发给模型的数据快照 */
    fun context(d: AppData, now: Int, request: String?, newItemId: Long?): String = buildJsonObject {
        val cur = d.settings.currency
        put("today_month", now)
        put("currency", cur.name)
        put("amount_unit", if (cur.decimals == 0) "1 = 1 ${cur.label}" else "1 = 0.01 ${cur.label}")
        put("carry_over", d.settings.carryOver)
        putJsonArray("months") {
            for (i in 0 until HORIZON) {
                val m = YM.plus(now, i)
                val st = d.stats(m)
                addJsonObject {
                    put("month", m)
                    put("budget", st.budget)
                    put("already_spent", st.spent)
                    put("planned", st.planned)
                    put("left", st.afterPlan)
                    if (i == 0 && st.carry != 0L) put("carry_in", st.carry)
                }
            }
        }
        putJsonArray("wishes") {
            d.items.filter { it.status == Status.WANT && !it.isMaybe }.sortedBy { it.id }.forEach { item ->
                val allocs = d.allocsOf(item.id)
                addJsonObject {
                    put("id", item.id)
                    put("name", item.name)
                    put("price", d.basePrice(item))
                    if (item.currency != cur) put("original_price", "${item.price} (${item.currency.name} 最小单位)")
                    put("priority", if (item.priority == 0) "特别想要" else "普通")
                    d.category(item.categoryId)?.let { put("category", it.name) }
                    if (item.note.isNotBlank()) put("note", item.note)
                    put("saved", allocs.filter { it.done }.sumOf { it.amount })
                    putJsonArray("current_plan") {
                        allocs.filter { !it.done }.forEach { a -> addJsonObject { put("month", a.month); put("amount", a.amount) } }
                    }
                    if (item.id == newItemId) put("is_new", true)
                }
            }
        }
        val maybe = d.items.filter { it.status == Status.WANT && it.isMaybe }.sortedBy { it.id }
        if (maybe.isNotEmpty()) putJsonArray("maybe_later") {
            maybe.forEach { item -> addJsonObject { put("name", item.name); put("price", d.basePrice(item)) } }
        }
        if (!request.isNullOrBlank()) put("user_request", request)
    }.toString()

    fun requestBody(
        model: String,
        context: String,
        effort: String?,
        drop: Set<String> = emptySet(),
    ): JsonObject = buildJsonObject {
        put("model", model)
        put("store", false)
        put("stream", true)
        putJsonArray("input") {
            addJsonObject { put("role", "developer"); put("content", INSTRUCTIONS) }
            addJsonObject { put("role", "user"); put("content", context) }
        }
        putJsonArray("tools") { add(tool()) }
        if ("tool_choice" !in drop) put("tool_choice", "required")
        if (effort != null && "reasoning" !in drop) putJsonObject("reasoning") { put("effort", effort) }
    }

    /** 从完成的 response 对象里取出 propose_plan 的参数 */
    fun parse(response: JsonObject): Pair<String, List<PlanChange>> {
        val output = response["output"] as? JsonArray ?: JsonArray(emptyList())
        val call = output.filterIsInstance<JsonObject>()
            .firstOrNull { it.str("type") == "function_call" && it.str("name") == TOOL }
        if (call == null) {
            val text = output.filterIsInstance<JsonObject>()
                .flatMap { (it["content"] as? JsonArray).orEmpty() }
                .filterIsInstance<JsonObject>()
                .mapNotNull { it.str("text") }
                .joinToString("\n")
                .take(200)
            throw AiError(if (text.isBlank()) "AI 没有给出安排，请再试一次" else "AI 没有给出安排：$text")
        }
        val args = Http.json(call.str("arguments") ?: "") ?: throw AiError("AI 的回复格式不对，请再试一次")
        val changes = (args["changes"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { c ->
            PlanChange(
                itemId = c.str("item_id")?.toLongOrNull() ?: return@mapNotNull null,
                action = c.str("action") ?: "keep",
                start = c.str("start_month")?.toIntOrNull() ?: 0,
                months = c.str("months")?.toIntOrNull() ?: 0,
                reason = c.str("reason") ?: "",
            )
        }
        return (args.str("summary") ?: "") to changes
    }

    /**
     * 把建议应用到数据上；不认识的物品、已买的、随缘的、非法参数都会被忽略或修正。
     * 小额（不超过开始月份单月预算）一律不分期，整件放到第一个放得下的月份。
     */
    fun apply(d: AppData, changes: List<PlanChange>, now: Int): AppData = changes.fold(d) { acc, c ->
        val item = acc.item(c.itemId)
        if (item == null || item.status != Status.WANT || item.isMaybe) return@fold acc
        when (c.action) {
            "plan" -> {
                val start = if (YM.valid(c.start)) maxOf(c.start, now) else now
                acc.planWithRule(item.id, start, c.months)
            }
            "clear" -> acc.unplan(item.id)
            else -> acc
        }
    }
}
