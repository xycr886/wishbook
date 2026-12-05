package app.lavender.wishbook.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.lavender.wishbook.data.*

data class MonthRow(val alloc: Allocation, val item: Item, val index: Int, val total: Int) {
    val installment get() = total > 1
    /** 这一笔点下去是「买了」还是「存好了」 */
    val isFinal get() = index >= total
    val isPurchase get() = item.status == Status.BOUGHT && item.boughtMonth == alloc.month
}

fun monthRows(d: AppData, m: Int): List<MonthRow> = d.allocations
    .filter { it.month == m }
    .mapNotNull { a ->
        val item = d.item(a.itemId) ?: return@mapNotNull null
        val all = d.allocsOf(item.id)
        MonthRow(a, item, all.indexOfFirst { it.id == a.id } + 1, all.size)
    }
    .sortedWith(compareBy({ it.item.priority }, { it.item.createdAt }))

@Composable
fun HomeScreen(
    data: AppData,
    month: Int,
    onMonth: (Int) -> Unit,
    open: (Modal) -> Unit,
    onToggleSaved: (Long) -> Unit,
    aiCard: @Composable () -> Unit = {},
) {
    val stats = data.stats(month)
    val rows = remember(data, month) { monthRows(data, month) }
    val planned = rows.filter { !it.alloc.done }
    val done = rows.filter { it.alloc.done }
    val currentMonth by rememberUpdatedState(month)
    var drag by remember { mutableFloatStateOf(0f) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            // 左右滑动切换月份，不必伸手去按顶部箭头
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { drag = 0f },
                    onDragEnd = {
                        if (drag > 160) onMonth(YM.plus(currentMonth, -1))
                        else if (drag < -160) onMonth(YM.plus(currentMonth, 1))
                    },
                ) { _, d -> drag += d }
            },
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { MonthBar(month, onMonth) }
        item { SummaryCard(stats) { open(Modal.Budget(month)) } }
        item { aiCard() }

        if (rows.isEmpty()) item { EmptyHint("这个月还没有安排", "点右下角的 + 从心愿里挑一件吧") }

        if (planned.isNotEmpty()) {
            item(key = "h_planned") { Box(Modifier.animateItem()) { SectionHeader("计划中", money(stats.planned)) } }
            items(planned, key = { it.alloc.id }) { r ->
                Box(Modifier.animateItem()) {
                    PlannedCard(
                        r,
                        onClick = { open(Modal.Actions(r.item.id, month)) },
                        onAction = { if (r.isFinal) open(Modal.Buy(r.item.id, month)) else onToggleSaved(r.alloc.id) },
                        category = data.category(r.item.categoryId),
                    )
                }
            }
        }
        if (done.isNotEmpty()) {
            item(key = "h_done") { Box(Modifier.animateItem()) { SectionHeader("已完成", money(stats.spent)) } }
            items(done, key = { it.alloc.id }) { r ->
                Box(Modifier.animateItem()) {
                    DoneCard(r, data.category(r.item.categoryId)) { open(Modal.Actions(r.item.id, month)) }
                }
            }
        }
    }
}

@Composable
private fun MonthBar(month: Int, onMonth: (Int) -> Unit) {
    val now = YM.now()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onMonth(YM.plus(month, -1)) }) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = "上个月")
        }
        Column(
            Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(enabled = month != now) { onMonth(now) },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(YM.label(month), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                if (month == now) "本月" else "点这里回到本月",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = { onMonth(YM.plus(month, 1)) }) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = "下个月")
        }
    }
}

@Composable
private fun SummaryCard(s: MonthStats, onBudget: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(28.dp), color = cs.primaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp)) {
            Text("剩余可用", style = MaterialTheme.typography.labelLarge, color = cs.onPrimaryContainer.copy(alpha = 0.7f))
            Text(
                money(s.remaining),
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.SemiBold,
                color = if (s.remaining < 0) cs.error else cs.onPrimaryContainer,
            )
            Spacer(Modifier.height(12.dp))
            val ratio = if (s.available <= 0) 1f else (s.spent.toFloat() / s.available).coerceIn(0f, 1f)
            LinearProgressIndicator(
                progress = { ratio },
                modifier = Modifier.fillMaxWidth().height(8.dp),
                color = if (s.remaining < 0) cs.error else cs.primary,
                trackColor = cs.surface.copy(alpha = 0.7f),
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth()) {
                Stat("预算", money(s.budget), Modifier.weight(1f), onClick = onBudget)
                Stat("已花", money(s.spent), Modifier.weight(1f))
                Stat("计划中", money(s.planned), Modifier.weight(1f))
            }
            if (s.carry != 0L) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "含往月结转 ${signedMoney(s.carry)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (s.carry < 0) cs.error else cs.onPrimaryContainer.copy(alpha = 0.75f),
                )
            }
            if (s.planned > 0) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "计划全部完成后还剩 ${money(s.afterPlan)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (s.afterPlan < 0) cs.error else cs.onPrimaryContainer.copy(alpha = 0.75f),
                )
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier, onClick: (() -> Unit)? = null) {
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f))
            if (onClick != null) {
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Rounded.Edit, contentDescription = "修改预算", modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
        Text(value, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

@Composable
private fun PlannedCard(r: MonthRow, category: Category?, onClick: () -> Unit, onAction: () -> Unit) {
    Panel(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PriorityDot(r.item.priority)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                ItemTitle(r.item)
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CatTag(category)
                    if (r.installment) Text("分期 ${r.index}/${r.total}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(money(r.alloc.amount), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                FilledTonalButton(
                    onClick = onAction,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                    modifier = Modifier.height(34.dp),
                ) { Text(if (r.isFinal) "买了" else "存好了", style = MaterialTheme.typography.labelLarge) }
            }
        }
    }
}

@Composable
private fun DoneCard(r: MonthRow, category: Category?, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Panel(onClick = onClick, color = cs.surfaceContainer) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = cs.primary.copy(alpha = 0.8f), modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                ItemTitle(r.item)
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CatTag(category)
                    val sub = when {
                        r.isPurchase && r.installment -> "已购买 · 实付 ${money(r.item.paidPrice ?: 0, r.item.currency)}"
                        r.isPurchase -> "已购买"
                        else -> "已存入 ${r.index}/${r.total}"
                    }
                    Text(sub, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                }
            }
            Text(money(r.alloc.amount), style = MaterialTheme.typography.titleMedium, color = cs.onSurfaceVariant)
        }
    }
}
