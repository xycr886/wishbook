package app.lavender.wishbook.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.lavender.wishbook.data.*

private val SortLabels = listOf("特别想要优先", "按价格", "最新添加")

@Composable
fun ListScreen(data: AppData, open: (Modal) -> Unit) {
    // 0 想要 / 1 已买 / 2 统计
    var seg by rememberSaveable { mutableIntStateOf(0) }
    val showBought = seg == 1
    var year by rememberSaveable { mutableIntStateOf(YM.now() / 100) }
    var catId by rememberSaveable { mutableStateOf<Long?>(null) }
    var sort by rememberSaveable { mutableIntStateOf(0) }
    var sortMenu by remember { mutableStateOf(false) }
    var showMaybe by rememberSaveable { mutableStateOf(false) }

    val filtered = remember(data, showBought, catId, sort) {
        data.items
            .filter { (it.status == Status.BOUGHT) == showBought && (catId == null || it.categoryId == catId) }
            .let { l ->
                when (sort) {
                    1 -> l.sortedByDescending { data.basePrice(it) }
                    2 -> l.sortedByDescending { it.createdAt }
                    else -> l.sortedWith(compareBy({ it.priority }, { -it.createdAt }))
                }
            }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("wishList"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text("心愿清单", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
        }
        item {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("想要", "已买", "统计").forEachIndexed { i, label ->
                    SegmentedButton(selected = seg == i, onClick = { seg = i }, shape = SegmentedButtonDefaults.itemShape(i, 3)) { Text(label) }
                }
            }
        }
        if (seg == 2) {
            statsItems(data, year) { year = it }
            return@LazyColumn
        }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(selected = catId == null, onClick = { catId = null }, label = { Text("全部") }) }
                items(data.categories, key = { it.id }) { c ->
                    FilterChip(selected = catId == c.id, onClick = { catId = if (catId == c.id) null else c.id }, label = { Text(c.name) })
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                // 随缘的不算进合计
                val counted = if (showBought) filtered else filtered.filterNot { it.isMaybe }
                val total = counted.sumOf { if (showBought) data.basePaid(it) else data.basePrice(it) }
                Text(
                    if (showBought) "共 ${counted.size} 件 · 累计花费 ${money(total)}" else "共 ${counted.size} 件 · 合计 ${money(total)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (!showBought) Box {
                    TextButton(onClick = { sortMenu = true }) { Text(SortLabels[sort]) }
                    DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                        SortLabels.forEachIndexed { i, s ->
                            DropdownMenuItem(text = { Text(s) }, onClick = { sort = i; sortMenu = false })
                        }
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                if (showBought) EmptyHint("还没有买过东西", "在本月页面点「买了」就会出现在这里")
                else EmptyHint("心愿清单是空的", "点右下角的 + 写下第一个心愿吧")
            }
        } else if (showBought) {
            // 已买按购买月份分组，最近的在前
            val groups = filtered.groupBy { it.boughtMonth ?: 0 }.toSortedMap(compareByDescending { it })
            groups.forEach { (m, list) ->
                item(key = "h$m") {
                    SectionHeader(if (m == 0) "未知月份" else YM.label(m), money(list.sumOf { data.basePaid(it) }))
                }
                items(list, key = { it.id }) { Box(Modifier.animateItem()) { BoughtCard(it, data.category(it.categoryId)) { open(Modal.Actions(it.id, null)) } } }
            }
        } else {
            val g = wantGroups(data, filtered)
            g.months.forEach { (m, rows) ->
                val over = data.stats(m).afterPlan
                item(key = "m$m") {
                    SectionHeader(
                        YM.label(m),
                        "合计 ${money(rows.sumOf { it.alloc.amount })}" + if (over < 0) " · 超支 ${money(-over)}" else "",
                        trailingColor = if (over < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(rows, key = { "a${it.alloc.id}" }) { r -> Box(Modifier.animateItem()) { MonthWishCard(data, r) { open(Modal.Actions(r.item.id, m)) } } }
            }
            if (g.unplanned.isNotEmpty()) {
                item(key = "unplanned") { SectionHeader("未安排", "${g.unplanned.size} 件 · ${money(g.unplanned.sumOf { data.basePrice(it) })}") }
                items(g.unplanned, key = { it.id }) { Box(Modifier.animateItem()) { WishCard(data, it) { open(Modal.Actions(it.id, null)) } } }
            }
            if (g.maybe.isNotEmpty()) {
                item(key = "maybe") {
                    SectionHeader(
                        (if (showMaybe) "▾ " else "▸ ") + "随缘",
                        "${g.maybe.size} 件 · 不计入预算",
                        onClick = { showMaybe = !showMaybe },
                    )
                }
                if (showMaybe) items(g.maybe, key = { it.id }) { Box(Modifier.animateItem()) { WishCard(data, it) { open(Modal.Actions(it.id, null)) } } }
            }
        }
    }
}

/** 「想要」页的分组：按计划月份（分期的每期各算一次）、未安排、随缘 */
data class WantGroups(
    val months: List<Pair<Int, List<MonthRow>>>,
    val unplanned: List<Item>,
    val maybe: List<Item>,
)

/** items 已按用户选的方式排好序，组内沿用这个顺序 */
fun wantGroups(d: AppData, items: List<Item>): WantGroups {
    val order = items.withIndex().associate { it.value.id to it.index }
    val active = items.filterNot { it.isMaybe }
    val rows = active.flatMap { item ->
        val all = d.allocsOf(item.id)
        all.mapIndexed { i, a -> MonthRow(a, item, i + 1, all.size) }
    }
    val months = rows.groupBy { it.alloc.month }.toSortedMap()
        .map { (m, l) -> m to l.sortedBy { order[it.item.id] } }
    return WantGroups(
        months = months,
        unplanned = active.filter { d.allocsOf(it.id).isEmpty() },
        maybe = items.filter { it.isMaybe },
    )
}

@Composable
private fun MonthWishCard(data: AppData, r: MonthRow, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Panel(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PriorityDot(r.item.priority)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                ItemTitle(r.item)
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CatTag(data.category(r.item.categoryId))
                    val text = buildString {
                        if (r.installment) append("第 ${r.index}/${r.total} 期 · 全价 ${money(r.item.price, r.item.currency)}")
                        else if (r.item.currency != data.settings.currency) append(money(r.item.price, r.item.currency))
                        if (r.alloc.done) append(if (isEmpty()) "已存" else " · 已存")
                    }
                    if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(money(r.alloc.amount), style = MaterialTheme.typography.titleMedium, color = if (r.alloc.done) cs.onSurfaceVariant else cs.onSurface)
        }
    }
}

@Composable
private fun WishCard(data: AppData, item: Item, onClick: () -> Unit) {
    Panel(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PriorityDot(item.priority)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                ItemTitle(item)
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CatTag(data.category(item.categoryId))
                    Text(planText(data, item), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(money(item.price, item.currency), style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun BoughtCard(item: Item, category: Category?, onClick: () -> Unit) {
    Panel(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                ItemTitle(item)
                Spacer(Modifier.height(4.dp))
                CatTag(category)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(money(item.paidPrice ?: item.price, item.currency), style = MaterialTheme.typography.titleMedium)
                if (item.paidPrice != null && item.paidPrice != item.price) {
                    Text(
                        money(item.price, item.currency),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textDecoration = TextDecoration.LineThrough,
                    )
                }
            }
        }
    }
}
