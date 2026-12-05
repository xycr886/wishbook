package app.lavender.wishbook

import app.lavender.wishbook.ai.AiError
import app.lavender.wishbook.ai.ChatAi
import app.lavender.wishbook.data.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ChatTest {
    private fun data(): Pair<AppData, Long> {
        val r = AppData(settings = Settings(defaultBudget = 30000)).upsertItem(Item(0, "长条副屏", 7000, categoryId = 2))
        return r.first to r.second
    }

    private fun action(kind: String, itemId: Long? = null, name: String? = null, price: Double? = null, currency: String? = null,
                       priority: Int? = null, category: String? = null, start: Int? = null, months: Int? = null) =
        ChatAction(0, kind, itemId, name, price, currency, priority, category, null, start, months)

    @Test fun bookKeepsMessagesAndActions() {
        var (b, id) = ChatBook().newConversation("想给我爸买江户切子，两万日元左右", 1)
        assertEquals("想给我爸买江户切子，两万日元左右".take(20), b.conv(id)!!.title)
        b = b.addMessage(id, "user", "你好", now = 2)
        b = b.addMessage(id, "assistant", "好呀", listOf(action("add", name = "江户切子", price = 20000.0)), now = 3)
        val msgs = b.conv(id)!!.messages
        assertEquals(listOf("user", "assistant"), msgs.map { it.role })
        // 每项提议都有自己的 id，可以单独标记
        val aid = msgs[1].actions[0].id
        assertTrue(aid > 0 && aid != msgs[1].id)
        b = b.setAction(id, aid) { it.copy(status = ChatAction.ACCEPTED) }
        assertEquals(ChatAction.ACCEPTED, b.conv(id)!!.messages[1].actions[0].status)
        assertTrue(b.delete(id).conversations.isEmpty())
    }

    @Test fun inputHasPersonaSnapshotSummaryAndHistory() {
        val (d, _) = data()
        var (b, id) = ChatBook().newConversation("x", 1)
        b = b.addMessage(id, "user", "旧消息", now = 1).addMessage(id, "error", "网络错误", now = 2).addMessage(id, "user", "新消息", now = 3)
        val conv = b.conv(id)!!.let { it.copy(summary = "用户想控制开销", messages = it.messages.mapIndexed { i, m -> if (i == 0) m.copy(summarized = true) else m }) }
        val input = ChatAi.input(conv, d, "我是测试人设", 202612)
        val texts = input.map { it.jsonObject["content"]!!.jsonPrimitive.content }
        assertTrue(texts[0].startsWith("我是测试人设"))
        assertTrue(texts[0].contains("propose_changes"))
        assertTrue(texts[1].contains("长条副屏"))
        assertTrue(texts[2].contains("用户想控制开销"))
        // 压缩过的和出错提示都不发给 AI
        assertEquals(listOf("新消息"), texts.drop(3))
    }

    @Test fun lastImageGoesAsInputImage() {
        val (d, _) = data()
        var (b, id) = ChatBook().newConversation("x", 1)
        b = b.addMessage(id, "user", "旧图", now = 1, image = "old.jpg").addMessage(id, "assistant", "好", now = 2)
            .addMessage(id, "user", "这个想要", now = 3, image = "new.jpg")
        val input = ChatAi.input(b.conv(id)!!, d, "人设", 202612) { "data:image/jpeg;base64,$it" }
        val last = input.last().jsonObject["content"]!!.jsonArray
        assertEquals("input_text", last[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("input_image", last[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("data:image/jpeg;base64,new.jpg", last[1].jsonObject["image_url"]!!.jsonPrimitive.content)
        // 之前的图片不重复发，只在文字里注明
        val earlier = input.dropLast(1).map { it.jsonObject["content"]!! }
        assertTrue(earlier.all { it is JsonPrimitive })
        assertTrue(earlier.any { it.jsonPrimitive.content.contains("旧图") && it.jsonPrimitive.content.contains("图片") })
    }

    @Test fun commentBodyHasPersonaRulesAndMonth() {
        val (d, _) = data()
        val body = ChatAi.commentBody("m", d, "我是人设", 202612, 202612)
        val input = body["input"]!!.jsonArray.map { it.jsonObject["content"]!!.jsonPrimitive.content }
        assertTrue(input[0].startsWith("我是人设"))
        assertTrue(input[0].contains("120 字"))
        assertTrue(input[1].contains("长条副屏") && input[1].contains("2026年12月"))
        assertNull(body["tools"])
        assertEquals(true, body["stream"]!!.jsonPrimitive.boolean)
    }

    @Test fun snapshotUsesNormalAmounts() {
        val d = AppData(settings = Settings(currency = Currency.CNY, defaultBudget = 300000))
            .upsertItem(Item(0, "Kindle", 15999, currency = Currency.USD)).first
        val snap = Json.parseToJsonElement(ChatAi.snapshot(d, 202612)).jsonObject
        val w = snap["wishes"]!!.jsonArray[0].jsonObject
        assertEquals(159.99, w["price"]!!.jsonPrimitive.double, 1e-9)
        assertEquals("USD", w["currency"]!!.jsonPrimitive.content)
        assertEquals(3000.0, snap["months"]!!.jsonArray[0].jsonObject["budget"]!!.jsonPrimitive.double, 1e-9)
    }

    @Test fun toolSchemaIsStrict() {
        val items = ChatAi.tool()["parameters"]!!.jsonObject["properties"]!!.jsonObject["actions"]!!.jsonObject["items"]!!.jsonObject
        val props = items["properties"]!!.jsonObject.keys
        val required = items["required"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertEquals(props, required)
        val body = ChatAi.requestBody("m", JsonArray(emptyList()), "medium", setOf("reasoning"))
        assertNull(body["reasoning"])
        assertEquals(false, body["store"]!!.jsonPrimitive.boolean)
    }

    @Test fun parseTextAndProposals() {
        val args = """{"actions":[{"kind":"add","item_id":null,"name":"江户切子","price":20000,"currency":"JPY","priority":0,"category":"生活","note":"给爸爸","start_month":202612,"months":1,"reason":"十二月要"}]}"""
        val resp = buildJsonObject {
            putJsonArray("output") {
                addJsonObject {
                    put("type", "message")
                    putJsonArray("content") { addJsonObject { put("type", "output_text"); put("text", "好，记下了") } }
                }
                addJsonObject { put("type", "function_call"); put("name", "propose_changes"); put("arguments", args); put("call_id", "c1") }
            }
        }
        val (text, actions) = ChatAi.parse(resp)
        assertEquals("好，记下了", text)
        val a = actions.single()
        assertEquals("add", a.kind); assertEquals("江户切子", a.name); assertEquals(20000.0, a.price!!, 0.0)
        assertEquals(0, a.priority); assertEquals(202612, a.startMonth); assertNull(a.itemId)
    }

    @Test(expected = AiError::class) fun parseEmptyFails() {
        ChatAi.parse(buildJsonObject { putJsonArray("output") {} })
    }

    @Test fun compactionKeepsRecentMessages() {
        var (b, id) = ChatBook().newConversation("x", 1)
        repeat(10) { i -> b = b.addMessage(id, if (i % 2 == 0) "user" else "assistant", "很长的话".repeat(500) + i, now = i.toLong()) }
        val conv = b.conv(id)!!
        assertTrue(ChatAi.needsCompaction(conv))
        assertEquals(10 - ChatAi.KEEP_RECENT, ChatAi.toCompact(conv).size)
        val after = ChatAi.applyCompaction(conv, "摘要")
        assertEquals("摘要", after.summary)
        assertEquals(ChatAi.KEEP_RECENT, after.messages.count { !it.summarized })
        assertFalse(ChatAi.needsCompaction(after))
        // 压缩请求里带上了旧摘要和要压的内容
        val body = ChatAi.compactionBody("m", after.copy(summary = "旧摘要", messages = conv.messages), AppData()).toString()
        assertTrue(body.contains("旧摘要") && body.contains("很长的话"))
    }

    @Test fun applyAddCreatesItemAndCategoryWithoutSplittingSmallOnes() {
        val (d, _) = data()
        val out = ChatAi.apply(d, action("add", name = "江户切子", price = 20000.0, currency = "JPY", priority = 0, category = "礼物", start = 202612, months = 4), 202612)
        val item = out.items.first { it.name == "江户切子" }
        assertEquals(20000L, item.price); assertEquals(0, item.priority)
        assertEquals("礼物", out.category(item.categoryId)!!.name)
        // 不超过单月预算：AI 说分 4 期也只安排一次
        assertEquals(listOf(202612 to 20000L), out.allocsOf(item.id).map { it.month to it.amount })
    }

    @Test fun applyUpdateDeleteAndPlan() {
        val (d0, id) = data()
        val d = d0.plan(id, 202612, 1)
        // 改成随缘：计划被撤掉
        val maybe = ChatAi.apply(d, action("update", itemId = id, priority = 2), 202612)
        assertTrue(maybe.item(id)!!.isMaybe)
        assertTrue(maybe.allocsOf(id).isEmpty())
        // 安排随缘的东西：先改回普通
        val planned = ChatAi.apply(maybe, action("plan", itemId = id, start = 202701, months = 1), 202612)
        assertEquals(Priority.NORMAL, planned.item(id)!!.priority)
        assertEquals(listOf(202701), planned.allocsOf(id).map { it.month })
        // 改价（美元，带小数）
        val usd = ChatAi.apply(d, action("update", itemId = id, price = 49.99, currency = "USD"), 202612)
        assertEquals(4999L, usd.item(id)!!.price); assertEquals(Currency.USD, usd.item(id)!!.currency)
        // 删除
        assertNull(ChatAi.apply(d, action("delete", itemId = id), 202612).item(id))
    }

    @Test fun applyRejectsMissingItems() {
        val (d, _) = data()
        val e = runCatching { ChatAi.apply(d, action("delete", itemId = 999), 202612) }.exceptionOrNull()
        assertTrue(e is IllegalArgumentException && e.message!!.contains("找不到"))
        assertTrue(runCatching { ChatAi.apply(d, action("add", name = "没价格"), 202612) }.isFailure)
    }

    @Test fun describeIsReadable() {
        val (d, id) = data()
        assertEquals("新增「江户切子」 ¥20,000 · 特别想要 · 安排到2026年12月",
            ChatAi.describe(action("add", name = "江户切子", price = 20000.0, currency = "JPY", priority = 0, start = 202612, months = 1), d))
        assertEquals("删除「长条副屏」", ChatAi.describe(action("delete", itemId = id), d))
        assertEquals("「长条副屏」从2027年1月起分 3 期", ChatAi.describe(action("plan", itemId = id, start = 202701, months = 3), d))
        assertEquals("修改「长条副屏」 随缘", ChatAi.describe(action("update", itemId = id, priority = 2), d))
    }
}
