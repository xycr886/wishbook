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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.lavender.wishbook.data.*

private val SortLabels = listOf("特别想要优先", "按价格", "最新添加")

@Composable
fun ListScreen(data: AppData, open: (Modal) -> Unit) {
    var showBought by rememberSaveable { mutableStateOf(false) }
    var catId by rememberSaveable { mutableStateOf<Long?>(null) }
    var sort by rememberSaveable { mutableIntStateOf(0) }
    var sortMenu by remember { mutableStateOf(false) }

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
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text("心愿清单", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
        }
        item {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(selected = !showBought, onClick = { showBought = false }, shape = SegmentedButtonDefaults.itemShape(0, 2)) { Text("想要") }
                SegmentedButton(selected = showBought, onClick = { showBought = true }, shape = SegmentedButtonDefaults.itemShape(1, 2)) { Text("已买") }
            }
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
                val total = filtered.sumOf { if (showBought) data.basePaid(it) else data.basePrice(it) }
                Text(
                    if (showBought) "共 ${filtered.size} 件 · 累计花费 ${money(total)}" else "共 ${filtered.size} 件 · 合计 ${money(total)}",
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
                items(list, key = { it.id }) { BoughtCard(it, data.category(it.categoryId)) { open(Modal.Actions(it.id, null)) } }
            }
        } else {
            items(filtered, key = { it.id }) { WishCard(data, it) { open(Modal.Actions(it.id, null)) } }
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
