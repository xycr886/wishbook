package app.lavender.wishbook

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import app.lavender.wishbook.data.*
import app.lavender.wishbook.ai.Ai
import app.lavender.wishbook.ai.AiState
import app.lavender.wishbook.ai.MonthComment
import app.lavender.wishbook.ui.CommentCard
import app.lavender.wishbook.ui.MaybeReminder
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import app.lavender.wishbook.ui.ChatScreen
import app.lavender.wishbook.ai.PlanChange
import app.lavender.wishbook.ai.Planner
import app.lavender.wishbook.ai.Proposal
import app.lavender.wishbook.ui.AiProposalSheet
import app.lavender.wishbook.ui.LocalSettings
import app.lavender.wishbook.ui.WishApp
import app.lavender.wishbook.ui.WishTheme
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h851dp-xxhdpi")
@OptIn(ExperimentalRoborazziApi::class)
class ScreenshotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var store: Store
    private val out = "build/shots"

    @Before fun seed() {
        store = Store.get(rule.activity)
        val m = YM.now()
        var d = AppData(settings = Settings(defaultBudget = 30000, carryOver = true, carryStart = YM.plus(m, -1)))
        fun add(name: String, price: Long, p: Int, cat: Long, note: String = ""): Long {
            val r = d.upsertItem(Item(0, name, price, p, cat, note)); d = r.first; return r.second
        }
        val cam = add("微单相机", 128000, 0, 2, "等黑五打折")
        val coat = add("羊毛大衣", 24800, 1, 1)
        val book = add("《夜间飞行》精装版", 2860, 1, 3)
        val lamp = add("床头阅读灯", 5980, 1, 4)
        add("机械键盘", 18500, 1, 2)
        add("香水小样套装", 4200, 2, 4)
        val ink = add("钢笔墨水", 1650, 1, 5)
        d = d.upsertItem(Item(0, "Kindle Paperwhite", 15999, 1, 2, currency = Currency.USD)).first
        d = d.plan(cam, YM.plus(m, -1), 4)
        d = d.toggleSaved(d.allocsOf(cam)[0].id).toggleSaved(d.allocsOf(cam)[1].id)
        d = d.plan(coat, m, 1).plan(book, m, 1).plan(lamp, m, 1)
        d = d.plan(ink, YM.plus(m, -1), 1).purchase(ink, YM.plus(m, -1), 1500)
        d = d.purchase(book, m, 2860)
        store.replaceAll(d)
    }

    /** 清单按月分组后，有些心愿在屏幕下方，先滚过去再点 */
    private fun clickInList(text: String) {
        rule.onNodeWithTag("wishList").performScrollToNode(hasText(text))
        rule.onNodeWithText(text).performClick()
    }

    private fun show() = rule.setContent { WishTheme { WishApp(store, Ai.get(rule.activity)) } }

    @Test fun home() { show(); rule.onRoot().captureRoboImage("$out/1_home.png") }

    @Test fun list() { show(); rule.onNodeWithText("心愿").performClick(); rule.onRoot().captureRoboImage("$out/2_list.png") }

    @Test fun settings() { show(); rule.onNodeWithText("设置").performClick(); rule.onRoot().captureRoboImage("$out/3_settings.png") }

    @Test fun plan() {
        show(); rule.onNodeWithText("心愿").performClick()
        clickInList("机械键盘")
        rule.onNodeWithText("安排到月份 / 分期").performClick()
        rule.waitForIdle()
        captureScreenRoboImage("$out/4_plan.png")
    }

    @Test fun buy() {
        show(); rule.onNodeWithText("心愿").performClick()
        clickInList("机械键盘")
        // 弹窗里有持续的动画，Compose 等不到空闲：停掉自动推进时钟，手动走一秒再截图
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText("标记为已购买").performClick()
        rule.mainClock.advanceTimeBy(1000)
        captureScreenRoboImage("$out/10_buy.png")
    }

    @Test fun editor() {
        show(); rule.onNodeWithText("心愿").performClick()
        clickInList("羊毛大衣")
        rule.onNodeWithText("编辑").performClick()
        rule.waitForIdle()
        captureScreenRoboImage("$out/5_editor.png")
    }

    @Test fun usdEditor() {
        show(); rule.onNodeWithText("心愿").performClick()
        clickInList("Kindle Paperwhite")
        rule.onNodeWithText("编辑").performClick()
        rule.waitForIdle()
        captureScreenRoboImage("$out/7_usd_editor.png")
    }

    @Test fun chat() {
        val d = store.state.value
        val kb = d.items.first { it.name == "机械键盘" }.id
        var (b, id) = ChatBook().newConversation("帮我看看哪些没必要买", 0)
        b = b.addMessage(id, "user", "帮我看看清单里哪些没必要买", now = 0)
        b = b.addMessage(id, "assistant", "键盘你之前说手上那把还能用……那就先放一放吧 (・_・;)\n另外江户切子我帮你记上了。", listOf(
            ChatAction(0, "update", itemId = kb, priority = 2, reason = "手上的还能用，先放进随缘"),
            ChatAction(0, "add", name = "江户切子", price = 20000.0, currency = "JPY", priority = 0, category = "生活",
                startMonth = YM.now(), months = 1, reason = "给爸爸的礼物，这个月要"),
        ), now = 0)
        b = b.setAction(id, b.conv(id)!!.messages[1].actions[0].id) { it.copy(status = ChatAction.ACCEPTED) }
        rule.setContent {
            WishTheme {
                androidx.compose.runtime.CompositionLocalProvider(LocalSettings provides d.settings) {
                    ChatScreen(b, d, AiState(signedIn = true), { _, _, _ -> null }, { _, _, _ -> }, {}, {})
                }
            }
        }
        rule.onNodeWithText("帮我看看哪些没必要买").performClick()
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("$out/9_chat.png")
    }

    @Test fun aiProposal() {
        val d = store.state.value
        val kb = d.items.first { it.name == "机械键盘" }.id
        val kindle = d.items.first { it.name.startsWith("Kindle") }.id
        val m = YM.now()
        val changes = listOf(
            PlanChange(kb, "plan", YM.plus(m, 1), 1, "这个月放不下，下个月整件买"),
            PlanChange(kindle, "plan", YM.plus(m, 3), 1, "不急，往后放"),
        )
        val p = Proposal("这个月已经超支了，所以把新东西都往后排；相机保持原计划。", changes, d, Planner.apply(d, changes, m))
        rule.setContent {
            WishTheme {
                androidx.compose.runtime.CompositionLocalProvider(LocalSettings provides d.settings) {
                    AiProposalSheet(p, {}, {})
                }
            }
        }
        rule.waitForIdle()
        captureScreenRoboImage("$out/8_ai_proposal.png")
    }

    @Test fun stats() {
        show()
        rule.onNodeWithText("心愿").performClick()
        rule.onNodeWithText("统计").performClick()
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("$out/11_stats.png")
    }

    /** 随缘放了很久的提醒 + AI 点评卡片 */
    @Test fun homeExtras() {
        val now = System.currentTimeMillis()
        store.replaceAll(store.state.value.let { d -> d.copy(items = d.items.map { if (it.isMaybe) it.copy(maybeSince = now - 130 * 86_400_000L) else it }) })
        val d = store.state.value
        val m = YM.now()
        val s = AiState(signedIn = true, comments = mapOf(m to MonthComment(m, "这个月大衣和台灯一起排进来，剩得不多了哦。相机还差两期，别看到打折就手滑——随缘里那瓶香水，其实可以等下个月再说。", 0)))
        rule.setContent {
            WishTheme {
                androidx.compose.runtime.CompositionLocalProvider(LocalSettings provides d.settings) {
                    androidx.compose.foundation.layout.Column(
                        androidx.compose.ui.Modifier.padding(16.dp),
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
                    ) {
                        CommentCard(s, m) {}
                        d.staleMaybe()?.let { MaybeReminder(it, it.maybeDays(now) ?: 0, {}, {}) }
                        CommentCard(AiState(signedIn = true, commenting = m, commentStream = "这个月大衣和台灯"), m) {}
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("$out/12_home_extras.png")
    }

    @Test @Config(qualifiers = "w393dp-h851dp-night-xxhdpi")
    fun homeDark() { show(); rule.onRoot().captureRoboImage("$out/6_home_dark.png") }
}
