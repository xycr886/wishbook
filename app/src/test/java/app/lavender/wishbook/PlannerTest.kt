package app.lavender.wishbook

import app.lavender.wishbook.ai.AiError
import app.lavender.wishbook.ai.PlanChange
import app.lavender.wishbook.ai.Planner
import app.lavender.wishbook.data.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PlannerTest {
    private fun sample(): Pair<AppData, List<Long>> {
        var d = AppData()
        val ids = listOf("相机" to 120000L, "大衣" to 24000L, "书" to 3000L).map { (n, p) ->
            val r = d.upsertItem(Item(0, n, p)); d = r.first; r.second
        }
        return d to ids
    }

    @Test fun requestBodyShape() {
        val b = Planner.requestBody("gpt-6.1-terra", "{}", "medium")
        assertEquals(false, b["store"]!!.jsonPrimitive.boolean)
        assertEquals(true, b["stream"]!!.jsonPrimitive.boolean)
        assertEquals("medium", b["reasoning"]!!.jsonObject["effort"]!!.jsonPrimitive.content)
        assertEquals("propose_plan", b["tools"]!!.jsonArray[0].jsonObject["name"]!!.jsonPrimitive.content)
        val dropped = Planner.requestBody("m", "{}", "medium", setOf("reasoning", "tool_choice"))
        assertNull(dropped["reasoning"]); assertNull(dropped["tool_choice"])
    }

    @Test fun contextHasWishesAndMonths() {
        val (d, ids) = sample()
        val ctx = Json.parseToJsonElement(Planner.context(d.plan(ids[0], 202612, 4), 202612, "相机三月前", ids[2])).jsonObject
        assertEquals(12, ctx["months"]!!.jsonArray.size)
        // 每月给出已安排和剩余，AI 才看得出哪个月还有空
        val first = ctx["months"]!!.jsonArray[0].jsonObject
        assertEquals(30000L, first["planned"]!!.jsonPrimitive.long)
        assertEquals(first["budget"]!!.jsonPrimitive.long - 30000L, first["left"]!!.jsonPrimitive.long)
        val wishes = ctx["wishes"]!!.jsonArray
        assertEquals(3, wishes.size)
        assertEquals(4, wishes[0].jsonObject["current_plan"]!!.jsonArray.size)
        assertEquals(true, wishes[2].jsonObject["is_new"]!!.jsonPrimitive.boolean)
        assertEquals("相机三月前", ctx["user_request"]!!.jsonPrimitive.content)
    }

    @Test fun parseFunctionCall() {
        val args = """{"summary":"好的","changes":[{"item_id":101,"action":"plan","start_month":202701,"months":3,"reason":"贵"}]}"""
        val resp = buildJsonObject {
            putJsonArray("output") {
                addJsonObject { put("type", "reasoning") }
                addJsonObject { put("type", "function_call"); put("name", "propose_plan"); put("arguments", args); put("call_id", "c1") }
            }
        }
        val (summary, changes) = Planner.parse(resp)
        assertEquals("好的", summary)
        assertEquals(listOf(PlanChange(101, "plan", 202701, 3, "贵")), changes)
    }

    @Test(expected = AiError::class) fun parseTextOnlyFails() {
        Planner.parse(buildJsonObject {
            putJsonArray("output") {
                addJsonObject { put("type", "message"); putJsonArray("content") { addJsonObject { put("type", "output_text"); put("text", "抱歉") } } }
            }
        })
    }

    @Test fun applyIsDefensive() {
        var (d, ids) = sample()
        d = d.purchase(ids[2], 202612, 3000)                       // 书已经买了
        val out = Planner.apply(d, listOf(
            PlanChange(ids[0], "plan", 202601, 40, ""),              // 过去的月份、超长期数 → 修正
            PlanChange(ids[1], "plan", 202702, 1, ""),
            PlanChange(ids[2], "plan", 202701, 1, ""),               // 已买 → 忽略
            PlanChange(999, "plan", 202701, 1, ""),                  // 不存在 → 忽略
        ), now = 202612)
        val cam = out.allocsOf(ids[0])
        assertEquals(24, cam.size)
        assertEquals(202612, cam.first().month)
        assertEquals(120000L, cam.sumOf { it.amount })
        assertEquals(listOf(202702), out.allocsOf(ids[1]).map { it.month })
        assertEquals(d.allocsOf(ids[2]), out.allocsOf(ids[2]))
        // clear
        assertTrue(Planner.apply(out, listOf(PlanChange(ids[1], "clear", 0, 0, "")), 202612).allocsOf(ids[1]).isEmpty())
    }

    @Test fun legacyLowPriorityBecomesNormal() {
        // 版本 3 之前的 2 是旧的「低」
        val d = AppData(schemaVersion = 2, items = listOf(Item(1, "a", 1, priority = 0), Item(2, "b", 1, priority = 2))).sanitized()
        assertEquals(listOf(0, 1), d.items.map { it.priority })
        assertEquals(AppData.SCHEMA_VERSION, d.schemaVersion)
        // 版本 3 的 2 是随缘，保留
        val v3 = AppData(items = listOf(Item(1, "a", 1, priority = 2), Item(2, "b", 1, priority = 7))).sanitized()
        assertEquals(listOf(2, 2), v3.items.map { it.priority })
    }

    @Test fun smallItemsAreNotSplit() {
        // 预算每月 30000；书 3000、大衣 24000 都是小额，AI 要分期也会被改成一次性
        val (d0, ids) = sample()
        val d = d0.copy(settings = d0.settings.copy(defaultBudget = 30000))
        val out = Planner.apply(d, listOf(
            PlanChange(ids[2], "plan", 202612, 4, ""),
            PlanChange(ids[0], "plan", 202612, 5, ""),                // 相机 120000 是大件，照常分期
        ), now = 202612)
        assertEquals(listOf(202612 to 3000L), out.allocsOf(ids[2]).map { it.month to it.amount })
        assertEquals(5, out.allocsOf(ids[0]).size)
    }

    @Test fun smallItemMovesToFirstMonthWithRoom() {
        val (d0, ids) = sample()
        // 12 月已被相机整件占掉，大衣 24000 放不下，整件挪到 1 月
        val d = d0.copy(settings = d0.settings.copy(defaultBudget = 30000)).plan(ids[0], 202612, 1)
        val out = Planner.apply(d, listOf(PlanChange(ids[1], "plan", 202612, 4, "")), now = 202612)
        assertEquals(listOf(202701 to 24000L), out.allocsOf(ids[1]).map { it.month to it.amount })
    }

    @Test fun maybeItemsAreLeftAlone() {
        var (d, ids) = sample()
        d = d.plan(ids[2], 202612, 1).setPriority(ids[2], Priority.MAYBE)
        assertTrue(d.allocsOf(ids[2]).isEmpty())                     // 改成随缘时撤掉计划
        val ctx = Json.parseToJsonElement(Planner.context(d, 202612, null, null)).jsonObject
        assertEquals(2, ctx["wishes"]!!.jsonArray.size)
        assertEquals("书", ctx["maybe_later"]!!.jsonArray[0].jsonObject["name"]!!.jsonPrimitive.content)
        val out = Planner.apply(d, listOf(PlanChange(ids[2], "plan", 202612, 1, "")), now = 202612)
        assertTrue(out.allocsOf(ids[2]).isEmpty())                   // AI 不能安排随缘的
    }
}
