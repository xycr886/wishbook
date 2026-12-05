package app.lavender.wishbook.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.lavender.wishbook.data.*
import java.time.LocalDate

private sealed interface SDialog {
    data object DefaultBudget : SDialog
    data class Rate(val c: Currency) : SDialog
    data class SwitchCur(val c: Currency) : SDialog
    data object AddCat : SDialog
    data class RenameCat(val c: Category) : SDialog
    data class DeleteCat(val c: Category) : SDialog
    data class ConfirmImport(val d: AppData) : SDialog
}

@Composable
fun SettingsScreen(store: Store, data: AppData, toast: (String) -> Unit, aiSection: @Composable () -> Unit = {}) {
    val ctx = LocalContext.current
    var dialog by remember { mutableStateOf<SDialog?>(null) }
    val s = data.settings
    val cs = MaterialTheme.colorScheme

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runCatching {
            ctx.contentResolver.openOutputStream(uri)!!.use { it.write(store.exportJson().toByteArray()) }
        }.onSuccess { toast("备份已导出") }.onFailure { toast("导出失败") }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            val text = ctx.contentResolver.openInputStream(uri)!!.use { String(it.readBytes()) }
            store.parseBackup(text)
        }.onSuccess { dialog = SDialog.ConfirmImport(it) }
            .onFailure { toast(it.message ?: "无法读取这个文件") }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("设置", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))

        aiSection()

        SectionHeader("货币")
        Panel {
            Text("记账货币", style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(8.dp))
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                Currency.entries.forEachIndexed { i, c ->
                    SegmentedButton(
                        selected = s.currency == c,
                        onClick = { if (s.currency != c) dialog = SDialog.SwitchCur(c) },
                        shape = SegmentedButtonDefaults.itemShape(i, Currency.entries.size),
                    ) { Text(c.label) }
                }
            }
            Spacer(Modifier.height(8.dp))
            SettingRow("1 美元 =", "${fmtRate(s.jpyPerUsd)} 日元") { dialog = SDialog.Rate(Currency.USD) }
            SettingRow("1 人民币 =", "${fmtRate(s.jpyPerCny)} 日元") { dialog = SDialog.Rate(Currency.CNY) }
            Text(
                "离线汇率，不会自动更新，点数字可以手动修改。",
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
            )
        }

        SectionHeader("预算")
        Panel {
            SettingRow("默认月预算", money(s.defaultBudget)) { dialog = SDialog.DefaultBudget }
            Text(
                "每个月都可以在「本月」页单独修改。",
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp),
            )
            HorizontalDivider(color = cs.outlineVariant)
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("结余转入下个月", style = MaterialTheme.typography.bodyLarge)
                    Text("没花完的钱留到下个月；超支也会从下个月扣。", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                Switch(checked = s.carryOver, onCheckedChange = { on ->
                    store.update { it.copy(settings = it.settings.copy(carryOver = on, carryStart = it.settings.carryStart ?: YM.now())) }
                })
            }
            if (s.carryOver) {
                val start = s.carryStart ?: YM.now()
                Stepper(
                    "从这个月开始算", YM.label(start),
                    onMinus = { store.update { it.copy(settings = it.settings.copy(carryStart = YM.plus(start, -1))) } },
                    onPlus = { store.update { it.copy(settings = it.settings.copy(carryStart = YM.plus(start, 1))) } },
                )
            }
        }

        SectionHeader("分类")
        Panel {
            data.categories.forEach { c ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).clip(CircleShape).background(CategoryColors[c.color.mod(CategoryColors.size)]))
                    Spacer(Modifier.width(12.dp))
                    Text(c.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = { dialog = SDialog.RenameCat(c) }) { Icon(Icons.Rounded.Edit, "重命名", tint = cs.onSurfaceVariant) }
                    IconButton(onClick = { dialog = SDialog.DeleteCat(c) }) { Icon(Icons.Rounded.Delete, "删除", tint = cs.onSurfaceVariant) }
                }
            }
            TextButton(onClick = { dialog = SDialog.AddCat }) {
                Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(6.dp)); Text("添加分类")
            }
        }

        SectionHeader("备份")
        Panel {
            ActionRow(Icons.Rounded.Share, "导出备份（JSON）") {
                exporter.launch("wishbook-${LocalDate.now()}.json")
            }
            ActionRow(Icons.Rounded.Refresh, "从备份恢复") {
                importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
            }
            Text(
                "数据只保存在这台手机里。换机或重装前记得先导出一份。",
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
            )
        }

        // 版本号直接读安装包，不再手写，免得升级时忘了改
        val version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "" }
        Text(
            "心愿簿 $version · 共 ${data.items.size} 个心愿",
            style = MaterialTheme.typography.labelSmall, color = cs.outline,
            modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }

    val close = { dialog = null }
    when (val d = dialog) {
        null -> {}
        SDialog.DefaultBudget -> TextInputDialog("默认月预算", moneyInput(s.defaultBudget, s.currency), true, close, cur = s.currency) { v ->
            store.update { it.copy(settings = it.settings.copy(defaultBudget = parseMoney(v, it.settings.currency) ?: 0)) }; close()
        }
        is SDialog.Rate -> RateDialog(d.c, s.jpyPer(d.c), close) { r ->
            store.update {
                it.copy(settings = if (d.c == Currency.CNY) it.settings.copy(jpyPerCny = r) else it.settings.copy(jpyPerUsd = r))
            }
            close()
        }
        is SDialog.SwitchCur -> AlertDialog(
            onDismissRequest = close,
            title = { Text("改用${d.c.label}记账？") },
            text = { Text("预算和每月的记录会按现在的汇率换算成${d.c.label}。物品本身的标价不变。") },
            confirmButton = { TextButton(onClick = { store.update { it.switchCurrency(d.c) }; close(); toast("已切换为${d.c.label}") }) { Text("切换") } },
            dismissButton = { TextButton(onClick = close) { Text("取消") } },
        )
        SDialog.AddCat -> TextInputDialog("新分类", "", false, close) { v -> store.update { it.addCategory(v) }; close() }
        is SDialog.RenameCat -> TextInputDialog("重命名分类", d.c.name, false, close) { v -> store.update { it.renameCategory(d.c.id, v) }; close() }
        is SDialog.DeleteCat -> {
            val n = data.items.count { it.categoryId == d.c.id }
            AlertDialog(
                onDismissRequest = close,
                title = { Text("删除分类「${d.c.name}」？") },
                text = { Text(if (n > 0) "有 $n 个心愿属于这个分类，删除后它们会变成「无分类」。" else "这个分类下还没有心愿。") },
                confirmButton = { TextButton(onClick = { store.update { it.deleteCategory(d.c.id) }; close() }) { Text("删除", color = cs.error) } },
                dismissButton = { TextButton(onClick = close) { Text("取消") } },
            )
        }
        is SDialog.ConfirmImport -> AlertDialog(
            onDismissRequest = close,
            title = { Text("用备份覆盖现有数据？") },
            text = {
                Text("备份里有 ${d.d.items.size} 个心愿、${d.d.categories.size} 个分类。\n当前手机上的数据会被全部替换，无法撤销。建议先导出一份当前数据。")
            },
            confirmButton = { TextButton(onClick = { store.replaceAll(d.d); close(); toast("已从备份恢复") }) { Text("覆盖恢复", color = cs.error) } },
            dismissButton = { TextButton(onClick = close) { Text("取消") } },
        )
    }
}

@Composable
private fun SettingRow(title: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable(onClick = onClick).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    }
}

private fun fmtRate(r: Double) = java.math.BigDecimal.valueOf(r).stripTrailingZeros().toPlainString()

@Composable
private fun RateDialog(c: Currency, current: Double, onDismiss: () -> Unit, onConfirm: (Double) -> Unit) {
    var text by remember { mutableStateOf(fmtRate(current)) }
    val v = text.toDoubleOrNull()?.takeIf { it > 0 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("1 ${c.label} = ? 日元") },
        text = {
            OutlinedTextField(
                text, { t -> text = t.filter { it.isDigit() || it == '.' }.take(10) },
                singleLine = true, suffix = { Text("日元") },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
                shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(v!!) }, enabled = v != null) { Text("确定") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
