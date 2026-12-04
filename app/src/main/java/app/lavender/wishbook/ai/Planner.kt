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
        你要为清单里的每一件心愿决定：安排在哪个月买、分几个月攒，还是暂不安排。

        规则：
        1. 每个月新安排的金额合计，不要超过该月「budget − already_spent」。carry_over 为 true 时，前面月份没用完的钱会累积到后面，可以利用；超支也会从后面扣。
        2. priority 为「特别想要」的优先安排；同一优先级里，兼顾先后（id 小的先来）和价格。
        3. 单月放不下的，分多个月攒（months > 1）。App 会把剩余金额平均分到每个月，最多 24 个月。
        4. saved 是已经存入的部分，不用再安排；你安排的是 price − saved。
        5. 不要安排到 today_month 之前。
        6. 钱实在不够时，用 action = "clear"（取消现有安排）或 "keep"（保持不动），并在 reason 里说明。
        7. 现有安排已经合理的就用 "keep"，不要为了改而改。
        8. 有 user_request 时，优先满足它。is_new 为 true 的是用户刚加进来的心愿。
        9. 金额都是记账货币的最小单位整数（见 amount_unit）。

        你必须调用 propose_plan 工具，并为每一件心愿给出一条 change。summary 和 reason 都用简体中文，简短自然。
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
                    if (i == 0 && st.carry != 0L) put("carry_in", st.carry)
                }
            }
        }
        putJsonArray("wishes") {
            d.items.filter { it.status == Status.WANT }.sortedBy { it.id }.forEach { item ->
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

    /** 把建议应用到数据上；不认识的物品、已买的物品、非法参数都会被忽略或修正 */
    fun apply(d: AppData, changes: List<PlanChange>, now: Int): AppData = changes.fold(d) { acc, c ->
        val item = acc.item(c.itemId)
        if (item == null || item.status != Status.WANT) return@fold acc
        when (c.action) {
            "plan" -> {
                val start = if (YM.valid(c.start)) maxOf(c.start, now) else now
                acc.plan(item.id, start, c.months.coerceIn(1, 24))
            }
            "clear" -> acc.unplan(item.id)
            else -> acc
        }
    }
}
