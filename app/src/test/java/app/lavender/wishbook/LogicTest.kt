package app.lavender.wishbook

import app.lavender.wishbook.data.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    private fun base(): Pair<AppData, Long> =
        AppData(settings = Settings(defaultBudget = 30000)).upsertItem(Item(0, "相机", 100000))

    @Test fun yearMonthMath() {
        assertEquals(202701, YM.plus(202612, 1))
        assertEquals(202512, YM.plus(202601, -1))
        assertEquals(202803, YM.plus(202612, 15))
    }

    @Test fun installmentSplitPutsRemainderLast() {
        val (d0, id) = base()
        val d = d0.plan(id, 202612, 3)
        assertEquals(listOf(33333L, 33333L, 33334L), d.allocsOf(id).map { it.amount })
        assertEquals(listOf(202612, 202701, 202702), d.allocsOf(id).map { it.month })
        // 计划中的不算已花
        assertEquals(0L, d.stats(202612).spent)
        assertEquals(33333L, d.stats(202612).planned)
    }

    @Test fun savingThenPurchaseWithDiscount() {
        val (d0, id) = base()
        var d = d0.plan(id, 202612, 3)
        val a = d.allocsOf(id)
        d = d.toggleSaved(a[0].id).toggleSaved(a[1].id)
        assertEquals(33333L, d.stats(202612).spent)
        // 第三个月买到，打折 9 万：差额落在购买月
        d = d.purchase(id, 202702, 90000)
        assertEquals(90000L - 66666L, d.stats(202702).spent)
        assertEquals(90000L, d.allocsOf(id).sumOf { it.amount })
        assertEquals(Status.BOUGHT, d.item(id)!!.status)
        // 撤销后恢复为计划
        d = d.undoPurchase(id)
        assertEquals(Status.WANT, d.item(id)!!.status)
        assertEquals(100000L, d.allocsOf(id).sumOf { it.amount })
        assertEquals(33334L, d.stats(202702).planned)
    }

    @Test fun earlyPurchaseDropsFuturePlans() {
        val (d0, id) = base()
        val d = d0.plan(id, 202612, 4).purchase(id, 202612, 100000)
        assertEquals(1, d.allocsOf(id).size)
        assertEquals(100000L, d.stats(202612).spent)
        assertEquals(0L, d.stats(202701).planned)
    }

    @Test fun replanKeepsSavedPart() {
        val (d0, id) = base()
        var d = d0.plan(id, 202612, 2)
        d = d.toggleSaved(d.allocsOf(id)[0].id)          // 已存 50000
        assertEquals(50000L, d.remainingToPlan(id))
        d = d.plan(id, 202701, 5)                          // 剩余重排 5 期
        assertEquals(listOf(50000L, 10000L, 10000L, 10000L, 10000L, 10000L), d.allocsOf(id).map { it.amount })
    }

    @Test fun carryOver() {
        val (d0, id) = base()
        var d = d0.copy(settings = d0.settings.copy(carryOver = true, carryStart = 202610))
        d = d.plan(id, 202610, 1).purchase(id, 202610, 40000)   // 10 月超支 1 万
        assertEquals(-10000L, d.stats(202610).remaining)
        assertEquals(-10000L, d.stats(202611).carry)
        assertEquals(20000L, d.stats(202611).remaining)
        assertEquals(20000L, d.stats(202612).carry)                // 11 月没花，结余 2 万
        d = d.copy(settings = d.settings.copy(carryOver = false))
        assertEquals(0L, d.stats(202612).carry)
    }

    @Test fun customBudget() {
        val d = AppData().setBudget(202612, 50000)
        assertEquals(50000L, d.stats(202612).budget)
        assertEquals(30000L, d.stats(202701).budget)
        assertEquals(30000L, d.setBudget(202612, null).stats(202612).budget)
    }

    @Test fun backupRoundTrip() {
        val (d0, id) = base()
        val d = d0.plan(id, 202612, 2).addCategory("游戏").setBudget(202612, 45000)
        val text = JsonFmt.encodeToString(AppData.serializer(), d)
        val back = JsonFmt.decodeFromString(AppData.serializer(), text).sanitized()
        assertEquals(d.items, back.items)
        assertEquals(d.allocations, back.allocations)
        assertEquals(d.budgets, back.budgets)
        assertTrue(back.nextId > (d.allocations.maxOf { it.id }))
    }

    @Test fun sanitizeDropsOrphans() {
        val bad = AppData(
            items = listOf(Item(5, "x", 100, categoryId = 999)),
            allocations = listOf(Allocation(6, 5, 202612, 100), Allocation(7, 42, 202612, 100), Allocation(8, 5, 202613, 1)),
            nextId = 1,
        ).sanitized()
        assertEquals(null, bad.items[0].categoryId)
        assertEquals(listOf(6L), bad.allocations.map { it.id })
        assertEquals(7L, bad.nextId)
    }

    @Test fun maybeKeepsSavedDeposits() {
        val (d0, id) = base()
        var d = d0.plan(id, 202612, 4)
        d = d.toggleSaved(d.allocsOf(id)[0].id).setPriority(id, Priority.MAYBE)
        assertEquals(listOf(true), d.allocsOf(id).map { it.done })
    }

    @Test fun wantGroupsByMonth() {
        var d = AppData(settings = Settings(defaultBudget = 30000))
        fun add(n: String, p: Long, pr: Int = 1): Long { val r = d.upsertItem(Item(0, n, p, pr)); d = r.first; return r.second }
        val cam = add("相机", 100000); val book = add("书", 3000); val lamp = add("灯", 5000); val bjd = add("BJD", 600, Priority.MAYBE)
        d = d.plan(cam, 202612, 4).plan(book, 202701, 1)
        val g = app.lavender.wishbook.ui.wantGroups(d, d.items)
        assertEquals(listOf(202612, 202701, 202702, 202703), g.months.map { it.first })
        assertEquals(listOf("相机", "书"), g.months[1].second.map { it.item.name })
        assertEquals("2/4", g.months[1].second[0].let { "${it.index}/${it.total}" })
        assertEquals(listOf(lamp), g.unplanned.map { it.id })
        assertEquals(listOf(bjd), g.maybe.map { it.id })
    }

    @Test fun purchaseInAnotherCurrency() {
        // 记账用人民币，登记价 600 元，在日本用日元付了 12000
        var d = AppData(settings = Settings(currency = Currency.CNY, defaultBudget = 300000, jpyPerCny = 20.0))
        val r = d.upsertItem(Item(0, "BJD", 60000, currency = Currency.CNY)); d = r.first
        d = d.purchase(r.second, 202612, 12000, Currency.JPY)
        val item = d.item(r.second)!!
        assertEquals(Currency.JPY, item.currency)
        assertEquals(12000L, item.price)        // 600 元 × 20 = 12000 日元
        assertEquals(12000L, item.paidPrice)
        assertEquals(60000L, d.stats(202612).spent)   // 记账货币里仍是 600 元
    }
}
