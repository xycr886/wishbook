package app.lavender.wishbook.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lavender.wishbook.data.*

@Composable
private fun Sheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

// ───────────────────────── 新增 / 编辑物品 ─────────────────────────

@Composable
fun ItemEditorSheet(data: AppData, item: Item?, assignMonth: Int?, onDismiss: () -> Unit, onSave: (Item) -> Unit) {
    var name by remember { mutableStateOf(item?.name ?: "") }
    val base = data.settings.currency
    var cur by remember { mutableStateOf(item?.currency ?: base) }
    var price by remember { mutableStateOf(item?.let { moneyInput(it.price, it.currency) } ?: "") }
    var priority by remember { mutableIntStateOf(item?.priority ?: 1) }
    var cat by remember { mutableStateOf(item?.categoryId) }
    var url by remember { mutableStateOf(item?.url ?: "") }
    var note by remember { mutableStateOf(item?.note ?: "") }
    val ok = name.isNotBlank() && parseMoney(price, cur) != null

    Sheet(onDismiss) {
        Text(if (item == null) "新的心愿" else "编辑心愿", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            name, { name = it.take(60) }, label = { Text("名称") }, singleLine = true,
            shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth(),
        )
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            Currency.entries.forEachIndexed { i, c ->
                SegmentedButton(
                    selected = cur == c,
                    onClick = {
                        // 切换货币时保留输入的数字，只去掉日元不支持的小数
                        if (c.decimals == 0) price = price.substringBefore('.')
                        cur = c
                    },
                    shape = SegmentedButtonDefaults.itemShape(i, Currency.entries.size),
                ) { Text(c.label) }
            }
        }
        val p = parseMoney(price, cur)
        MoneyField(
            price, { price = it }, "价格", cur,
            hint = if (cur != base && p != null) "≈ " + formatMoney(data.settings.convert(p, cur, base), base, base) else null,
        )

        Text("优先级", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            PriorityLabels.forEachIndexed { i, l ->
                SegmentedButton(selected = priority == i, onClick = { priority = i }, shape = SegmentedButtonDefaults.itemShape(i, PriorityLabels.size)) { Text(l) }
            }
        }

        Text("分类", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = cat == null, onClick = { cat = null }, label = { Text("无") })
            data.categories.forEach { c ->
                FilterChip(selected = cat == c.id, onClick = { cat = c.id }, label = { Text(c.name) })
            }
        }

        OutlinedTextField(
            url, { url = it.trim() }, label = { Text("链接（可选）") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            note, { note = it.take(500) }, label = { Text("备注（可选）") }, minLines = 2,
            shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth(),
        )
        if (item == null && assignMonth != null) {
            Text("保存后接着安排到 ${YM.label(assignMonth)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Button(
            onClick = {
                onSave(
                    (item ?: Item(0, "", 0)).copy(
                        name = name.trim(), price = parseMoney(price, cur)!!, currency = cur, priority = priority,
                        categoryId = cat, url = url.trim(), note = note.trim(),
                    )
                )
            },
            enabled = ok,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = MaterialTheme.shapes.large,
        ) { Text("保存") }
    }
}

// ───────────────────────── 物品操作 ─────────────────────────

@Composable
fun ItemActionsSheet(store: Store, data: AppData, item: Item, month: Int?, set: (Modal?) -> Unit, toast: (String) -> Unit) {
    val ctx = LocalContext.current
    val close = { set(null) }
    val allocs = data.allocsOf(item.id)
    val here = month?.let { m -> allocs.firstOrNull { it.month == m } }
    val cs = MaterialTheme.colorScheme

    Sheet(close) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PriorityDot(item.priority)
            Spacer(Modifier.width(10.dp))
            Text(item.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (item.status == Status.BOUGHT) "实付 ${money(item.paidPrice ?: item.price, item.currency)}" else money(item.price, item.currency),
                style = MaterialTheme.typography.titleMedium, color = cs.primary,
            )
            CatTag(data.category(item.categoryId))
            Text(
                if (item.status == Status.BOUGHT) "${item.boughtMonth?.let { YM.label(it) } ?: ""} 已购买" else planText(data, item),
                style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant,
            )
        }
        if (item.note.isNotBlank()) Text(item.note, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        if (item.url.isNotBlank()) Text(item.url, style = MaterialTheme.typography.bodySmall, color = cs.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)

        HorizontalDivider(color = cs.outlineVariant)

        Column {
            if (item.status == Status.WANT) {
                ActionRow(Icons.Rounded.ShoppingCart, "标记为已购买") { set(Modal.Buy(item.id, month ?: YM.now())) }
                if (item.isMaybe) {
                    ActionRow(Icons.Rounded.DateRange, "加入计划（改为普通）") {
                        store.update { it.setPriority(item.id, Priority.NORMAL) }
                        set(Modal.Plan(item.id, store.state.value.firstFit(item.id, YM.now())))
                    }
                } else {
                    ActionRow(Icons.Rounded.DateRange, if (allocs.any { !it.done }) "重新安排 / 分期" else "安排到月份 / 分期") {
                        set(Modal.Plan(item.id, month ?: allocs.firstOrNull { !it.done }?.month ?: YM.now()))
                    }
                }
                if (here != null && allocs.size > 1) {
                    if (!here.done) ActionRow(Icons.Rounded.CheckCircle, "这期已存入") {
                        store.update { it.toggleSaved(here.id) }; close(); toast("这期已存入 ✓")
                    } else ActionRow(Icons.Rounded.Refresh, "撤销这期的存入") {
                        store.update { it.toggleSaved(here.id) }; close()
                    }
                }
                if (here != null && !here.done) {
                    ActionRow(Icons.Rounded.Close, "移出${YM.short(here.month)}") {
                        store.update { it.unplan(item.id, here.month) }; close()
                    }
                } else if (allocs.any { !it.done }) {
                    ActionRow(Icons.Rounded.Close, "取消未完成的计划") {
                        store.update { it.unplan(item.id) }; close()
                    }
                }
                if (!item.isMaybe) ActionRow(Icons.Rounded.FavoriteBorder, "改为随缘（先放着，不进计划）") {
                    store.update { it.setPriority(item.id, Priority.MAYBE) }; close(); toast("已改为随缘")
                }
            } else {
                ActionRow(Icons.Rounded.Refresh, "撤销购买（改回想要）") {
                    store.update { it.undoPurchase(item.id) }; close(); toast("已改回「想要」")
                }
            }
            ActionRow(Icons.Rounded.Edit, "编辑") { set(Modal.Edit(item.id)) }
            if (item.url.isNotBlank()) ActionRow(Icons.AutoMirrored.Rounded.Send, "打开链接") {
                val u = if (item.url.contains("://")) item.url else "https://${item.url}"
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }
                    .onFailure { toast("打不开这个链接") }
            }
            ActionRow(Icons.Rounded.Delete, "删除", color = cs.error) { set(Modal.Delete(item.id)) }
        }
    }
}

// ───────────────────────── 安排 / 分期 ─────────────────────────

@Composable
fun PlanSheet(data: AppData, item: Item, initialStart: Int, onDismiss: () -> Unit, onConfirm: (Int, Int) -> Unit) {
    var start by remember { mutableIntStateOf(initialStart) }
    var n by remember { mutableIntStateOf(data.allocsOf(item.id).count { !it.done }.coerceAtLeast(1)) }
    val total = data.remainingToPlan(item.id)
    val saved = data.basePrice(item) - total
    val preview = remember(data, start, n) { data.plan(item.id, start, n) }
    val rows = preview.allocsOf(item.id).filter { !it.done }
    val cs = MaterialTheme.colorScheme

    Sheet(onDismiss) {
        Text("安排「${item.name}」", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            if (saved > 0) "还需攒 ${money(total)}（已存入 ${money(saved)}）" else "共 ${money(total)}",
            style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
        )
        if (total <= 0) {
            Text("已经攒够啦，直接标记购买就好。", style = MaterialTheme.typography.bodyMedium)
        } else {
            Stepper("从", YM.label(start), { start = YM.plus(start, -1) }, { start = YM.plus(start, 1) })
            Stepper("分几个月", "$n 个月", { n-- }, { n++ }, minusEnabled = n > 1, plusEnabled = n < 24)

            Panel {
                rows.forEach { a ->
                    val left = preview.stats(a.month).afterPlan
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(YM.label(a.month), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Column(horizontalAlignment = Alignment.End) {
                            Text(money(a.amount), style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (left < 0) "该月会超支 ${money(-left)}" else "该月计划后余 ${money(left)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (left < 0) cs.error else cs.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        Button(
            onClick = { onConfirm(start, n) },
            enabled = total > 0,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = MaterialTheme.shapes.large,
        ) { Text(if (n == 1) "安排到${YM.short(start)}" else "分 $n 个月攒") }
    }
}

// ───────────────────────── 确认购买 ─────────────────────────

@Composable
fun PurchaseDialog(item: Item, initialMonth: Int, onDismiss: () -> Unit, onConfirm: (Int, Long, Currency) -> Unit) {
    val settings = LocalSettings.current
    // 实际付款可以用别的货币（比如登记的是人民币，在日本用日元买）
    var cur by remember { mutableStateOf(item.currency) }
    var price by remember { mutableStateOf(moneyInput(item.price, item.currency)) }
    var month by remember { mutableIntStateOf(initialMonth) }
    val p = parseMoney(price, cur)
    val listed = settings.convert(item.price, item.currency, cur)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("买到啦") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(item.name, style = MaterialTheme.typography.titleMedium)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    Currency.entries.forEachIndexed { i, c ->
                        SegmentedButton(
                            selected = cur == c,
                            onClick = {
                                if (c != cur) {
                                    // 换货币时把登记价换算过去，方便直接改成实付
                                    price = moneyInput(settings.convert(item.price, item.currency, c), c)
                                    cur = c
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(i, Currency.entries.size),
                        ) { Text(c.label) }
                    }
                }
                MoneyField(
                    price, { price = it }, "实际价格", cur,
                    hint = if (cur != settings.currency && p != null)
                        "≈ " + formatMoney(settings.convert(p, cur, settings.currency), settings.currency, settings.currency) else null,
                )
                if (p != null && p != listed) {
                    val d = p - listed
                    Text(
                        if (d < 0) "比登记的便宜了 ${money(-d, cur)}" else "比登记的贵了 ${money(d, cur)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (d < 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                }
                Stepper("记在", YM.short(month), { month = YM.plus(month, -1) }, { month = YM.plus(month, 1) })
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(month, p!!, cur) }, enabled = p != null) { Text("确认购买") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

// ───────────────────────── 从清单挑选 ─────────────────────────

@Composable
fun PickSheet(data: AppData, month: Int, onDismiss: () -> Unit, onPick: (Long) -> Unit, onNew: () -> Unit) {
    val candidates = remember(data, month) {
        data.items
            .filter { it.status == Status.WANT && data.allocations.none { a -> a.itemId == it.id && a.month == month && !a.done } }
            .sortedWith(compareBy({ it.priority }, { -it.createdAt }))
    }
    Sheet(onDismiss) {
        Text("加入${YM.label(month)}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        OutlinedButton(onClick = onNew, modifier = Modifier.fillMaxWidth().height(48.dp), shape = MaterialTheme.shapes.large) {
            Icon(Icons.Rounded.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("写一个新心愿")
        }
        if (candidates.isEmpty()) {
            Text("清单里没有可以安排的心愿了。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        candidates.forEach { item ->
            Panel(onClick = { onPick(item.id) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PriorityDot(item.priority)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        ItemTitle(item)
                        Text(planText(data, item), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(money(item.price, item.currency), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}
