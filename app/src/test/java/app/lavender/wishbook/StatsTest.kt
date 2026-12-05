package app.lavender.wishbook

import app.lavender.wishbook.data.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class StatsTest {
    private fun ms(y: Int, m: Int) = LocalDate.of(y, m, 10).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val day = 86_400_000L

    @Test fun yearStatsCountsPurchasesByMonthAndCategory() {
        var d = AppData(settings = Settings(defaultBudget = 30000))
        fun add(name: String, price: Long, cat: Long?, created: Long, cur: Currency = Currency.JPY): Long {
            val r = d.upsertItem(Item(0, name, price, categoryId = cat, currency = cur)); d = r.first
            d = d.copy(items = d.items.map { if (it.id == r.second) it.copy(createdAt = created) else it })
            return r.second
        }
        val a = add("相机", 100000, 2, ms(2025, 10))
        val b = add("书", 3000, 3, ms(2026, 1))
        val c = add("大衣", 20000, 1, ms(2026, 2))
        val old = add("去年买的", 5000, 1, ms(2025, 1))
        d = d.plan(a, 202603, 1).purchase(a, 202603, 90000)
        d = d.plan(b, 202603, 1).purchase(b, 202603, 3000)
        d = d.plan(c, 202605, 1).purchase(c, 202605, 20000)
        d = d.plan(old, 202502, 1).purchase(old, 202502, 5000)

        val s = d.yearStats(2026, now = 202612)
        assertEquals(3, s.boughtCount)
        assertEquals(113000L, s.total)
        assertEquals(93000L, s.monthly[2])
        assertEquals(20000L, s.monthly[4])
        assertEquals(3, s.busiestMonth)
        assertEquals(2, s.activeMonths)
        assertEquals("数码", s.byCategory.first().first?.name)
        assertEquals("相机", s.priciest?.name)
        // 去年十月记下，今年三月买到
        assertEquals("相机" to 5, s.longestWait?.let { it.first.name to it.second })
        assertEquals(2, s.added)
        assertEquals(10000L, s.saved)
        assertEquals(12 * 30000L, s.budget)
        assertEquals(113000L, s.used)
        assertEquals(listOf(2026, 2025), d.statYears(now = 202612))
        // 还没到的年份不算预算
        assertEquals(0L, d.yearStats(2027, now = 202612).budget)
    }

    @Test fun maybeReminderUsesMaybeSinceOrCreatedAt() {
        val now = System.currentTimeMillis()
        var (d, id) = AppData().upsertItem(Item(0, "香水", 4200, priority = Priority.MAYBE))
        assertNotNull(d.item(id)!!.maybeSince)
        assertNull(d.staleMaybe(now))   // 刚放进去不提醒
        d = d.copy(items = d.items.map { it.copy(maybeSince = now - 100 * day) })
        assertEquals(id, d.staleMaybe(now)?.id)
        // 回答还想要：重新计时
        d = d.keepMaybe(id, now)
        assertNull(d.staleMaybe(now + 10 * day))
        // 旧数据没有 maybeSince，按 createdAt
        d = d.copy(items = d.items.map { it.copy(maybeSince = null, createdAt = now - 120 * day) })
        assertEquals(120L, d.item(id)!!.maybeDays(now))
        assertEquals(id, d.staleMaybe(now)?.id)
        // 改成普通就清掉，改回随缘重新计时
        d = d.setPriority(id, Priority.NORMAL)
        assertNull(d.item(id)!!.maybeSince)
        assertNull(d.staleMaybe(now))
        d = d.setPriority(id, Priority.MAYBE)
        assertTrue(d.item(id)!!.maybeSince!! > now - day)
    }
}
