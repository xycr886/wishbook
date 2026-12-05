package app.lavender.wishbook.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lavender.wishbook.data.*

/** 心愿页的「统计」：一年的花费、分类占比和几条年度回顾 */
fun LazyListScope.statsItems(data: AppData, year: Int, onYear: (Int) -> Unit) {
    val s = data.yearStats(year)
    val years = data.statYears()
    item(key = "s_year") { YearBar(year, years, onYear) }
    item(key = "s_head") { HeadlineCard(s) }
    if (s.boughtCount == 0) {
        item(key = "s_empty") { EmptyHint("${year} 年还没有买过东西", "在本月页面点「买了」，这里就会慢慢热闹起来") }
    } else {
        item(key = "s_bars") { MonthBars(s) }
        item(key = "s_cats") { CategoryShare(s) }
    }
    item(key = "s_review") { ReviewCard(data, s) }
}

@Composable
private fun YearBar(year: Int, years: List<Int>, onYear: (Int) -> Unit) {
    val min = years.minOrNull() ?: year
    val max = maxOf(years.maxOrNull() ?: year, YM.now() / 100)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onYear(year - 1) }, enabled = year > min) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = "上一年")
        }
        Text("${year} 年", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        IconButton(onClick = { onYear(year + 1) }, enabled = year < max) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = "下一年")
        }
    }
}

@Composable
private fun HeadlineCard(s: YearStats) {
    val cs = MaterialTheme.colorScheme
    Panel(color = cs.primaryContainer) {
        Text("这一年买心愿一共花了", style = MaterialTheme.typography.labelLarge, color = cs.onPrimaryContainer)
        Text(money(s.total), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, color = cs.onPrimaryContainer)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Stat("买到", "${s.boughtCount} 件")
            Stat("新记下", "${s.added} 个")
            if (s.activeMonths > 0) Stat("月均", money(s.total / s.activeMonths))
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    val cs = MaterialTheme.colorScheme
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = cs.onPrimaryContainer.copy(alpha = 0.75f))
        Text(value, style = MaterialTheme.typography.titleSmall, color = cs.onPrimaryContainer)
    }
}

/** 12 个月的柱状图，最多的那个月标出金额 */
@Composable
private fun MonthBars(s: YearStats) {
    val cs = MaterialTheme.colorScheme
    val maxV = (s.monthly.maxOrNull() ?: 0L).coerceAtLeast(1L)
    val top = s.busiestMonth
    val now = YM.now()
    Panel {
        Text("每月花费", style = MaterialTheme.typography.titleSmall)
        top?.let {
            Text("最多的是 ${it} 月：${money(s.monthly[it - 1])}", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
        }
        Spacer(Modifier.height(12.dp))
        val bar = cs.primary
        val dim = cs.primary.copy(alpha = 0.35f)
        val track = cs.surfaceContainerHighest
        Canvas(Modifier.fillMaxWidth().height(120.dp)) {
            val slot = size.width / 12f
            val w = slot * 0.56f
            val r = CornerRadius(w / 2.5f)
            s.monthly.forEachIndexed { i, v ->
                val x = slot * i + (slot - w) / 2
                drawRoundRect(track, Offset(x, 0f), Size(w, size.height), r)
                if (v > 0) {
                    val h = (size.height * v / maxV).coerceAtLeast(w * 0.6f)
                    drawRoundRect(if (i + 1 == top) bar else dim, Offset(x, size.height - h), Size(w, h), r)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth()) {
            for (m in 1..12) {
                val isNow = s.year * 100 + m == now
                Text(
                    "$m", Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isNow) cs.primary else cs.outline,
                    fontWeight = if (isNow) FontWeight.SemiBold else null,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
    }
}

/** 分类占比：一根分段条 + 图例 */
@Composable
private fun CategoryShare(s: YearStats) {
    val cs = MaterialTheme.colorScheme
    val total = s.total.coerceAtLeast(1L)
    fun color(c: Category?) = c?.let { CategoryColors[it.color.mod(CategoryColors.size)] } ?: cs.outlineVariant
    Panel {
        Text("花在哪儿了", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            s.byCategory.filter { it.second > 0 }.forEach { (c, v) ->
                Box(Modifier.weight(v.toFloat() / total).fillMaxHeight().background(color(c)))
            }
        }
        Spacer(Modifier.height(12.dp))
        s.byCategory.forEach { (c, v) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(color(c)))
                Spacer(Modifier.width(8.dp))
                Text(c?.name ?: "未分类", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Text("${Math.round(v * 100.0 / total)}%", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                Spacer(Modifier.width(12.dp))
                Text(money(v), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.widthIn(min = 72.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
    }
}

/** 年度回顾：几条有意思的事实 */
@Composable
private fun ReviewCard(d: AppData, s: YearStats) {
    val lines = buildList {
        s.priciest?.let { add("最贵的一件" to "${it.name} · ${money(d.basePaid(it))}") }
        s.longestWait?.let { (item, n) -> add("等得最久" to "${item.name} · 惦记了 $n 个月才买到") }
        s.byCategory.firstOrNull()?.let { (c, _) -> add("最爱买" to (c?.name ?: "未分类")) }
        if (s.budget > 0) {
            val pct = Math.round(s.used * 100.0 / s.budget)
            add("预算用掉" to "${money(s.used)} / ${money(s.budget)}（$pct%）")
            if (s.budget > s.used) add("还攒着" to money(s.budget - s.used))
        }
        if (s.saved > 0) add("比标价省下" to money(s.saved))
    }
    if (lines.isEmpty()) return
    val cs = MaterialTheme.colorScheme
    Panel {
        Text("${s.year} 年度回顾", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(8.dp))
        lines.forEach { (k, v) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text(k, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.width(88.dp))
                Text(v, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
