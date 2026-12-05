package app.lavender.wishbook.data

import kotlinx.serialization.Serializable
import java.time.LocalDate

/** 月份统一用 yyyymm 整数表示，例如 202612。 */
object YM {
    fun now(): Int = LocalDate.now().let { it.year * 100 + it.monthValue }
    private fun idx(ym: Int) = (ym / 100) * 12 + (ym % 100 - 1)
    private fun of(i: Int) = (i / 12) * 100 + i % 12 + 1
    fun plus(ym: Int, n: Int) = of(idx(ym) + n)
    fun valid(ym: Int) = ym % 100 in 1..12 && ym / 100 in 1970..9999
    fun label(ym: Int) = "${ym / 100}年${ym % 100}月"
    fun short(ym: Int, ref: Int = now()) =
        if (ym / 100 == ref / 100) "${ym % 100}月" else "${ym / 100 % 100}年${ym % 100}月"
}

@Serializable
enum class Status { WANT, BOUGHT }

/** 金额一律用最小单位的整数存储：日元 = 1 元，人民币 / 美元 = 1 分。 */
@Serializable
enum class Currency(val decimals: Int, val label: String) {
    JPY(0, "日元"), CNY(2, "人民币"), USD(2, "美元");
    val scale: Long get() = if (decimals == 0) 1 else 100
}

@Serializable
data class Category(val id: Long, val name: String, val color: Int = 0)

@Serializable
data class Item(
    val id: Long,
    val name: String,
    /** 以 currency 的最小单位计 */
    val price: Long,
    /** 0 特别想要 / 1 普通 / 2 随缘（不进每月计划） */
    val priority: Int = 1,
    val categoryId: Long? = null,
    val note: String = "",
    val url: String = "",
    val status: Status = Status.WANT,
    /** 实付，同样以物品自己的 currency 计 */
    val paidPrice: Long? = null,
    val boughtMonth: Int? = null,
    val createdAt: Long = 0,
    val currency: Currency = Currency.JPY,
    /** 放进随缘（或上次确认「还想要」）的时间；为空时按 createdAt 算 */
    val maybeSince: Long? = null,
)

/**
 * 物品在某个月占用的一笔钱。单月购买 = 一条；分 N 期攒钱 = N 条。
 * done = 用户已确认（已存入 / 已购买），只有 done 的才计入「已花」。
 */
@Serializable
data class Allocation(
    val id: Long,
    val itemId: Long,
    val month: Int,
    val amount: Long,
    val done: Boolean = false,
)

@Serializable
data class MonthBudget(val month: Int, val amount: Long)

@Serializable
data class Settings(
    /** 记账货币：预算、分配、统计都以它的最小单位存储 */
    val currency: Currency = Currency.JPY,
    /** 离线汇率：1 单位外币 = 多少日元 */
    val jpyPerCny: Double = 24.1,
    val jpyPerUsd: Double = 160.8,
    val defaultBudget: Long = 30000,
    val carryOver: Boolean = false,
    val carryStart: Int? = null,
)

const val CATEGORY_COLORS = 8

val DefaultCategories = listOf(
    Category(1, "服饰", 0), Category(2, "数码", 1), Category(3, "书籍", 2),
    Category(4, "生活", 3), Category(5, "爱好", 4),
)

@Serializable
data class AppData(
    val schemaVersion: Int = SCHEMA_VERSION,
    val exportedAt: String? = null,
    val nextId: Long = 100,
    val settings: Settings = Settings(),
    val categories: List<Category> = DefaultCategories,
    val items: List<Item> = emptyList(),
    val budgets: List<MonthBudget> = emptyList(),
    val allocations: List<Allocation> = emptyList(),
) {
    companion object { const val SCHEMA_VERSION = 4 }
}

/** 优先级：随缘的心愿只放在清单里，不进每月计划 */
object Priority {
    const val HIGH = 0
    const val NORMAL = 1
    const val MAYBE = 2
}

val Item.isMaybe get() = priority == Priority.MAYBE

// ───────────────────────── 货币 ─────────────────────────

fun Settings.jpyPer(c: Currency) = when (c) {
    Currency.JPY -> 1.0
    Currency.CNY -> jpyPerCny
    Currency.USD -> jpyPerUsd
}

/** 把 from 货币的最小单位金额换算成 to 货币的最小单位金额 */
fun Settings.convert(minor: Long, from: Currency, to: Currency): Long {
    if (from == to) return minor
    val value = minor.toDouble() / from.scale * jpyPer(from) / jpyPer(to)
    return Math.round(value * to.scale)
}

fun AppData.toBase(minor: Long, from: Currency) = settings.convert(minor, from, settings.currency)
fun AppData.basePrice(item: Item) = toBase(item.price, item.currency)
fun AppData.basePaid(item: Item) = toBase(item.paidPrice ?: item.price, item.currency)

/** 切换记账货币：预算和所有分配按当前汇率换算一次。 */
fun AppData.switchCurrency(to: Currency): AppData {
    val from = settings.currency
    if (from == to) return this
    fun c(v: Long) = settings.convert(v, from, to)
    return copy(
        settings = settings.copy(currency = to, defaultBudget = c(settings.defaultBudget)),
        budgets = budgets.map { it.copy(amount = c(it.amount)) },
        allocations = allocations.map { it.copy(amount = c(it.amount)) },
    )
}

// ───────────────────────── 查询 ─────────────────────────

data class MonthStats(
    val budget: Long,
    val customBudget: Boolean,
    val carry: Long,
    val spent: Long,
    val planned: Long,
) {
    val available get() = budget + carry
    val remaining get() = available - spent
    val afterPlan get() = remaining - planned
}

fun AppData.item(id: Long) = items.firstOrNull { it.id == id }
fun AppData.category(id: Long?) = id?.let { c -> categories.firstOrNull { it.id == c } }
fun AppData.allocsOf(itemId: Long) = allocations.filter { it.itemId == itemId }.sortedBy { it.month }
fun AppData.budgetOf(m: Int) = budgets.firstOrNull { it.month == m }?.amount ?: settings.defaultBudget
private fun AppData.spentOf(m: Int) = allocations.filter { it.month == m && it.done }.sumOf { it.amount }

fun AppData.stats(m: Int): MonthStats {
    var carry = 0L
    val start = settings.carryStart
    if (settings.carryOver && start != null) {
        var cur: Int = start
        while (cur < m) {
            carry += budgetOf(cur) - spentOf(cur)
            cur = YM.plus(cur, 1)
        }
    }
    return MonthStats(
        budget = budgetOf(m),
        customBudget = budgets.any { it.month == m },
        carry = carry,
        spent = spentOf(m),
        planned = allocations.filter { it.month == m && !it.done }.sumOf { it.amount },
    )
}

/** 还需要安排的金额 = 价格 − 已存入的部分 */
fun AppData.remainingToPlan(itemId: Long): Long {
    val it = item(itemId) ?: return 0
    return (basePrice(it) - allocsOf(itemId).filter { a -> a.done }.sumOf { a -> a.amount }).coerceAtLeast(0)
}

// ───────────────────────── 修改（全部返回新对象） ─────────────────────────

fun AppData.upsertItem(draft: Item): Pair<AppData, Long> {
    if (draft.id == 0L) {
        val now = System.currentTimeMillis()
        val new = draft.copy(id = nextId, createdAt = now, maybeSince = if (draft.isMaybe) now else null)
        return copy(nextId = nextId + 1, items = items + new) to new.id
    }
    val old = item(draft.id) ?: return this to draft.id
    val since = when {
        !draft.isMaybe -> null
        !old.isMaybe -> System.currentTimeMillis()
        else -> old.maybeSince
    }
    val saved = draft.copy(maybeSince = since)
    var d = copy(items = items.map { if (it.id == draft.id) saved else it })
    // 改成随缘：未完成的计划撤掉，已存入的保留
    if (draft.isMaybe && !old.isMaybe) return d.unplan(draft.id) to draft.id
    // 改了价格：差额由最后一笔未确认的分配承担
    if (d.basePrice(old) != d.basePrice(draft) && draft.status == Status.WANT) {
        val mine = d.allocsOf(draft.id)
        val diff = d.basePrice(draft) - mine.sumOf { it.amount }
        val last = mine.lastOrNull { !it.done }
        if (last != null && last.amount + diff >= 0) {
            d = d.copy(allocations = d.allocations.map { if (it.id == last.id) it.copy(amount = it.amount + diff) else it })
        }
    }
    return d to draft.id
}

fun AppData.deleteItem(id: Long) =
    copy(items = items.filterNot { it.id == id }, allocations = allocations.filterNot { it.itemId == id })

/** 从 start 开始分 months 个月安排。已确认的存入保留，只重排剩余金额。 */
fun AppData.plan(itemId: Long, start: Int, months: Int): AppData {
    val total = remainingToPlan(itemId)
    val kept = allocations.filterNot { it.itemId == itemId && !it.done }
    if (total <= 0) return copy(allocations = kept)
    val n = months.coerceIn(1, 60)
    val base = total / n
    val rem = total % n
    var next = nextId
    val new = (0 until n)
        .map { i -> Allocation(next++, itemId, YM.plus(start, i), base + if (i == n - 1) rem else 0) }
        .filter { it.amount > 0 }
    return copy(nextId = next, allocations = kept + new)
}

/** 不超过 month 当月预算的算小额，小额不分期 */
fun AppData.isSmall(itemId: Long, month: Int) = remainingToPlan(itemId) <= budgetOf(month)

/**
 * 从 from 起找第一个放得下这件心愿（整件）的月份；最多往后看 horizon 个月，都放不下就用 from。
 * 「放得下」= 撤掉它自己的旧计划后，该月计划后余额（开了结转时含结转）够用。
 */
fun AppData.firstFit(itemId: Long, from: Int, horizon: Int = 24): Int {
    val need = remainingToPlan(itemId)
    val d = unplan(itemId)
    for (i in 0 until horizon) {
        val m = YM.plus(from, i)
        if (d.stats(m).afterPlan >= need) return m
    }
    return from
}

/** 按规则安排：小额（不超过开始月份单月预算）一律不分期，整件放到第一个放得下的月份 */
fun AppData.planWithRule(itemId: Long, start: Int, months: Int): AppData {
    val n = months.coerceIn(1, 24)
    return if (n > 1 && isSmall(itemId, start)) plan(itemId, firstFit(itemId, start), 1) else plan(itemId, start, n)
}

/** 修改优先级；改成随缘时撤掉未完成的计划 */
fun AppData.setPriority(itemId: Long, p: Int): AppData {
    val it = item(itemId) ?: return this
    return upsertItem(it.copy(priority = p.coerceIn(Priority.HIGH, Priority.MAYBE))).first
}

// ───────────────────────── 随缘提醒 ─────────────────────────

/** 随缘里放了这么多天还没动，就问一句还要不要 */
const val MAYBE_REMIND_DAYS = 90L

/** 在随缘里放了多少天；不知道从什么时候开始的返回 null */
fun Item.maybeDays(nowMs: Long): Long? {
    val since = maybeSince ?: createdAt.takeIf { it > 0 } ?: return null
    return (nowMs - since) / 86_400_000L
}

/** 放得最久、该提醒的那件随缘心愿 */
fun AppData.staleMaybe(nowMs: Long = System.currentTimeMillis()): Item? = items
    .filter { it.status == Status.WANT && it.isMaybe }
    .mapNotNull { i -> i.maybeDays(nowMs)?.takeIf { it >= MAYBE_REMIND_DAYS }?.let { i to it } }
    .maxByOrNull { it.second }?.first

/** 回答「还想要」：重新开始计时 */
fun AppData.keepMaybe(itemId: Long, nowMs: Long = System.currentTimeMillis()) =
    copy(items = items.map { if (it.id == itemId) it.copy(maybeSince = nowMs) else it })

fun AppData.unplan(itemId: Long, month: Int? = null) = copy(
    allocations = allocations.filterNot { it.itemId == itemId && !it.done && (month == null || it.month == month) }
)

fun AppData.toggleSaved(allocId: Long) =
    copy(allocations = allocations.map { if (it.id == allocId) it.copy(done = !it.done) else it })

/**
 * 确认购买：之前已存入的各期保留；其余未确认的计划删除；
 * 在购买月记一笔「实付 − 已存入」，于是改价的差额自然落在购买当月。
 * price 以 paidIn 货币计（不传就是物品自己的货币）。用别的货币付的，
 * 物品改成那个货币，登记价按汇率换算过去，方便对比便宜了还是贵了。
 */
fun AppData.purchase(itemId: Long, month: Int, price: Long, paidIn: Currency? = null): AppData {
    val old = item(itemId) ?: return this
    if (paidIn != null && paidIn != old.currency) {
        val moved = old.copy(currency = paidIn, price = settings.convert(old.price, old.currency, paidIn))
        return copy(items = items.map { if (it.id == itemId) moved else it }).purchase(itemId, month, price)
    }
    val cur = old.currency
    val saved = allocations.filter { it.itemId == itemId && it.done && it.month != month }
    val rest = allocations.filterNot { it.itemId == itemId }
    val final = Allocation(nextId, itemId, month, toBase(price, cur) - saved.sumOf { it.amount }, done = true)
    return copy(
        nextId = nextId + 1,
        allocations = rest + saved + final,
        items = items.map {
            if (it.id == itemId) it.copy(status = Status.BOUGHT, paidPrice = price, boughtMonth = month) else it
        },
    )
}

fun AppData.undoPurchase(itemId: Long): AppData {
    val target = item(itemId) ?: return this
    val m = target.boughtMonth
    val savedElsewhere = allocations.filter { it.itemId == itemId && it.done && it.month != m }.sumOf { it.amount }
    return copy(
        items = items.map {
            if (it.id == itemId) it.copy(status = Status.WANT, paidPrice = null, boughtMonth = null) else it
        },
        allocations = allocations.map {
            if (it.itemId == itemId && it.month == m && it.done)
                it.copy(done = false, amount = (basePrice(target) - savedElsewhere).coerceAtLeast(0))
            else it
        },
    )
}

fun AppData.setBudget(m: Int, amount: Long?) =
    copy(budgets = budgets.filterNot { it.month == m } + listOfNotNull(amount?.let { MonthBudget(m, it) }))

fun AppData.addCategory(name: String) =
    copy(nextId = nextId + 1, categories = categories + Category(nextId, name, categories.size % CATEGORY_COLORS))

fun AppData.renameCategory(id: Long, name: String) =
    copy(categories = categories.map { if (it.id == id) it.copy(name = name) else it })

fun AppData.deleteCategory(id: Long) = copy(
    categories = categories.filterNot { it.id == id },
    items = items.map { if (it.categoryId == id) it.copy(categoryId = null) else it },
)

/** 导入或读取时清理：去重、去掉孤立引用、修正 nextId、迁移旧版本数据。 */
fun AppData.sanitized(): AppData {
    val cats = categories.distinctBy { it.id }
    val catIds = cats.map { it.id }.toSet()
    // 版本 3 之前没有「随缘」，priority = 2 是 1.1 的「低」，按普通处理
    val legacy = schemaVersion < 3
    val its = items.distinctBy { it.id }.map {
        var x = it
        if (legacy && x.priority == Priority.MAYBE) x = x.copy(priority = Priority.NORMAL)
        if (x.categoryId != null && x.categoryId !in catIds) x = x.copy(categoryId = null)
        if (x.boughtMonth != null && !YM.valid(x.boughtMonth!!)) x = x.copy(boughtMonth = null)
        x.copy(priority = x.priority.coerceIn(Priority.HIGH, Priority.MAYBE))
    }
    val itemIds = its.map { it.id }.toSet()
    val als = allocations.distinctBy { it.id }.filter { it.itemId in itemIds && YM.valid(it.month) }
    val maxId = (cats.map { it.id } + its.map { it.id } + als.map { it.id }).maxOrNull() ?: 0
    return copy(
        schemaVersion = AppData.SCHEMA_VERSION,
        exportedAt = null,
        categories = cats,
        items = its,
        allocations = als,
        budgets = budgets.filter { YM.valid(it.month) }.distinctBy { it.month },
        settings = settings.copy(
            carryStart = settings.carryStart?.takeIf { YM.valid(it) },
            jpyPerCny = settings.jpyPerCny.takeIf { it > 0 } ?: 24.1,
            jpyPerUsd = settings.jpyPerUsd.takeIf { it > 0 } ?: 160.8,
        ),
        nextId = maxOf(nextId, maxId + 1),
    )
}
