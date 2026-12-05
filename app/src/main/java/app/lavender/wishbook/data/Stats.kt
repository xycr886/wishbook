package app.lavender.wishbook.data

import java.time.Instant
import java.time.ZoneId

/** 一年的统计（年度回顾）。金额都已换算成记账货币。 */
data class YearStats(
    val year: Int,
    /** 1～12 月各月买东西花的钱（按购买月份、实付） */
    val monthly: List<Long>,
    val total: Long,
    val boughtCount: Int,
    /** 分类 → 花费，从多到少；null 表示未分类 */
    val byCategory: List<Pair<Category?, Long>>,
    /** 这一年最贵的一件 */
    val priciest: Item?,
    /** 等得最久的一件（从记下到买到） 和等了几个月 */
    val longestWait: Pair<Item, Int>?,
    /** 这一年新记下的心愿数 */
    val added: Int,
    /** 这一年各月预算合计（到本月为止）与实际存入/花掉的 */
    val budget: Long,
    val used: Long,
    /** 买得比标价省下的钱（实付低于标价的部分） */
    val saved: Long,
) {
    val busiestMonth: Int? get() = monthly.withIndex().filter { it.value > 0 }.maxByOrNull { it.value }?.let { it.index + 1 }
    val activeMonths get() = monthly.count { it > 0 }
}

private fun yearOfMillis(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).year

/** 有数据的年份，最近的在前；至少包含今年 */
fun AppData.statYears(now: Int = YM.now()): List<Int> =
    (items.mapNotNull { it.boughtMonth?.div(100) } + items.filter { it.createdAt > 0 }.map { yearOfMillis(it.createdAt) } + (now / 100))
        .distinct().sortedDescending()

/** 记下到买到隔了几个月 */
private fun monthsBetween(createdAt: Long, boughtMonth: Int): Int {
    val z = Instant.ofEpochMilli(createdAt).atZone(ZoneId.systemDefault())
    val from = z.year * 12 + z.monthValue - 1
    val to = (boughtMonth / 100) * 12 + boughtMonth % 100 - 1
    return (to - from).coerceAtLeast(0)
}

fun AppData.yearStats(year: Int, now: Int = YM.now()): YearStats {
    val bought = items.filter { it.status == Status.BOUGHT && it.boughtMonth?.div(100) == year }
    val monthly = (1..12).map { m -> bought.filter { it.boughtMonth == year * 100 + m }.sumOf { basePaid(it) } }
    val byCat = bought.groupBy { it.categoryId }
        .map { (c, l) -> category(c) to l.sumOf { basePaid(it) } }
        .sortedByDescending { it.second }
    val waits = bought.filter { it.createdAt > 0 }.map { it to monthsBetween(it.createdAt, it.boughtMonth!!) }
    val lastMonth = if (year < now / 100) 12 else if (year > now / 100) 0 else now % 100
    val months = (1..lastMonth).map { year * 100 + it }
    return YearStats(
        year = year,
        monthly = monthly,
        total = monthly.sum(),
        boughtCount = bought.size,
        byCategory = byCat,
        priciest = bought.maxByOrNull { basePaid(it) },
        longestWait = waits.filter { it.second > 0 }.maxByOrNull { it.second },
        added = items.count { it.createdAt > 0 && yearOfMillis(it.createdAt) == year },
        budget = months.sumOf { budgetOf(it) },
        used = months.sumOf { m -> allocations.filter { it.month == m && it.done }.sumOf { it.amount } },
        saved = bought.sumOf { b -> b.paidPrice?.let { p -> toBase((b.price - p).coerceAtLeast(0), b.currency) } ?: 0L },
    )
}
