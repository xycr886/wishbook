package app.lavender.wishbook.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lavender.wishbook.ai.Ai
import app.lavender.wishbook.ai.AiState
import app.lavender.wishbook.ai.Busy
import app.lavender.wishbook.ai.ChatAi
import app.lavender.wishbook.ai.Proposal
import app.lavender.wishbook.data.*

private val Efforts = listOf("low" to "低", "medium" to "中", "high" to "高")

/** 设置页里的「AI 助手」一块 */
@Composable
fun AiSettingsSection(ai: Ai, s: AiState) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var modelMenu by remember { mutableStateOf(false) }
    var editPersona by remember { mutableStateOf(false) }

    SectionHeader("AI 助手")
    Panel {
        if (!s.signedIn) {
            Text(
                "登录 ChatGPT 后，AI 会按预算帮你安排每个月买什么、贵的东西分几个月攒，也可以在「问 AI」里和它聊心愿。用的是你 ChatGPT 套餐（Plus / Pro）的额度，不额外收费。",
                style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            if (s.busy == Busy.LOGIN) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    SelectionContainer(modifier = Modifier.weight(1f)) {
                        Text(s.loginStatus ?: "正在浏览器里登录…", style = MaterialTheme.typography.bodyMedium)
                    }
                    TextButton(onClick = { ai.cancel() }) { Text("取消") }
                }
            } else {
                s.loginStatus?.let { status ->
                    SelectionContainer { Text(status, color = cs.error) }
                    Spacer(Modifier.height(8.dp))
                }
                Button(
                    onClick = {
                        ai.login { url ->
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = MaterialTheme.shapes.large,
                ) { Text("使用 ChatGPT 登录") }
            }
        } else {
            SettingLine("账号", s.email ?: "已登录")
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    s.check ?: "已登录，还没测试 AI 连接",
                    style = MaterialTheme.typography.bodySmall,
                    color = when (s.checkOk) { true -> cs.primary; false -> cs.error; null -> cs.onSurfaceVariant },
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { ai.testConnection() }) { Text("测试连接") }
            }
            HorizontalDivider(color = cs.outlineVariant, modifier = Modifier.padding(vertical = 4.dp))
            Box {
                val current = s.models.firstOrNull { it.slug == s.prefs.model }?.name ?: s.prefs.model ?: "加载中…"
                SettingLine("模型", current) {
                    if (s.models.isEmpty()) ai.loadModels()
                    modelMenu = true
                }
                DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                    if (s.models.isEmpty()) DropdownMenuItem(text = { Text("正在获取模型列表…") }, onClick = { modelMenu = false })
                    s.models.forEach { m ->
                        DropdownMenuItem(
                            text = { Text(m.name) },
                            onClick = { ai.setPrefs { it.copy(model = m.slug) }; modelMenu = false },
                            trailingIcon = if (m.slug == s.prefs.model) ({ Text("✓", color = cs.primary) }) else null,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("思考程度", style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(8.dp))
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                Efforts.forEachIndexed { i, (key, label) ->
                    SegmentedButton(
                        selected = s.prefs.effort == key,
                        onClick = { ai.setPrefs { it.copy(effort = key) } },
                        shape = SegmentedButtonDefaults.itemShape(i, Efforts.size),
                    ) { Text(label) }
                }
            }
            Spacer(Modifier.height(4.dp))
            SettingLine("对话人设", if (s.prefs.persona == null) "默认（Claude娘）" else "自定义") { editPersona = true }
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("加心愿后自动安排", style = MaterialTheme.typography.bodyLarge)
                    Text("每加一件，AI 就把所有心愿重新排一遍，确认后才生效。", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                Switch(checked = s.prefs.auto, onCheckedChange = { v -> ai.setPrefs { it.copy(auto = v) } })
            }
            TextButton(onClick = { ai.logout() }) { Text("退出登录", color = cs.error) }
        }
    }
    if (editPersona) PersonaDialog(
        current = s.prefs.persona ?: ChatAi.DEFAULT_PERSONA,
        onDismiss = { editPersona = false },
        onReset = { ai.setPrefs { it.copy(persona = null) }; editPersona = false },
    ) { text ->
        val t = text.trim()
        ai.setPrefs { it.copy(persona = if (t.isEmpty() || t == ChatAi.DEFAULT_PERSONA) null else t) }
        editPersona = false
    }
}

/** 「问 AI」里 AI 的说话方式 */
@Composable
private fun PersonaDialog(current: String, onDismiss: () -> Unit, onReset: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("对话人设") },
        text = {
            Column {
                Text("「问 AI」里 AI 用这个人设和你说话。算钱和改清单的规矩是固定的，不受人设影响。", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    text, { text = it.take(3000) },
                    minLines = 6, maxLines = 12, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = onReset) { Text("恢复默认") }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun SettingLine(title: String, value: String, onClick: (() -> Unit)? = null) {
    val base = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
    Row(
        (if (onClick != null) base.clickable(onClick = onClick) else base).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(
            value, style = MaterialTheme.typography.bodyMedium,
            color = if (onClick != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp),
        )
    }
}

/** 本月页上的 AI 入口 / 进行中提示 */
@Composable
fun AiCard(s: AiState, onStart: () -> Unit, onCancel: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    if (s.busy == Busy.PLANNING) {
        Panel(color = cs.secondaryContainer) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text("AI 正在帮你安排…", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = onCancel) { Text("取消") }
            }
        }
    } else if (s.signedIn) {
        FilledTonalButton(
            onClick = onStart,
            enabled = s.busy == null,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = MaterialTheme.shapes.large,
        ) {
            Icon(Icons.Rounded.Star, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("让 AI 安排一下")
        }
    }
}

/** 手动发起时可以补一句要求 */
@Composable
fun AiRequestDialog(onDismiss: () -> Unit, onStart: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("让 AI 安排") },
        text = {
            Column {
                Text("AI 会按预算把所有心愿重新排一遍，你确认后才会改。", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    text, { text = it.take(200) },
                    label = { Text("有什么要求？（可选）") },
                    placeholder = { Text("比如：相机想在三月前买到") },
                    minLines = 2, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onStart(text.trim()) }) { Text("开始") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** AI 建议的预览：哪些心愿改了怎么改，以及对接下来几个月的影响 */
@Composable
fun AiProposalSheet(p: Proposal, onDismiss: () -> Unit, onApply: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val now = YM.now()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = cs.background,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("AI 的建议", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            if (p.summary.isNotBlank()) Text(p.summary, style = MaterialTheme.typography.bodyMedium)

            p.effective.forEach { c ->
                val item = p.after.item(c.itemId) ?: return@forEach
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PriorityDot(item.priority)
                        Spacer(Modifier.width(10.dp))
                        ItemTitle(item, Modifier.weight(1f))
                        Text(money(p.after.basePrice(item)), style = MaterialTheme.typography.titleSmall)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "${planText(p.before, item)}  →  ${planText(p.after, item)}",
                        style = MaterialTheme.typography.labelLarge, color = cs.primary,
                    )
                    if (c.reason.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(c.reason, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                }
            }

            SectionHeader("之后几个月的剩余")
            Panel {
                for (i in 0 until 6) {
                    val m = YM.plus(now, i)
                    val before = p.before.stats(m).afterPlan
                    val after = p.after.stats(m).afterPlan
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(YM.label(m), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        if (before != after) {
                            Text(money(before), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                            Text("  →  ", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }
                        Text(
                            money(after), style = MaterialTheme.typography.titleSmall,
                            color = if (after < 0) cs.error else cs.onSurface,
                        )
                    }
                }
            }

            Button(onClick = onApply, modifier = Modifier.fillMaxWidth().height(52.dp), shape = MaterialTheme.shapes.large) {
                Text("全部应用")
            }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("先不用") }
        }
    }
}

/** 本月页上的 AI 点评：有就显示，没有时给个按钮；右上角可以重新生成 */
@Composable
fun CommentCard(s: AiState, month: Int, onRefresh: () -> Unit) {
    if (!s.signedIn) return
    val cs = MaterialTheme.colorScheme
    val c = s.comments[month]
    val generating = s.commenting == month
    val text = if (generating) s.commentStream.orEmpty() else c?.text
    if (text == null && !generating) {
        TextButton(onClick = onRefresh, enabled = s.commenting == null, modifier = Modifier.fillMaxWidth()) {
            Text("让 AI 点评一下这个月")
        }
        return
    }
    Panel(color = cs.tertiaryContainer.copy(alpha = 0.55f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("AI 点评", style = MaterialTheme.typography.labelLarge, color = cs.onTertiaryContainer, modifier = Modifier.weight(1f))
            if (generating) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                IconButton(onClick = onRefresh, enabled = s.commenting == null, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "重新点评", modifier = Modifier.size(18.dp), tint = cs.onTertiaryContainer)
                }
            }
        }
        Text(
            text.orEmpty().ifEmpty { "正在看这个月的账…" },
            style = MaterialTheme.typography.bodyMedium,
            color = if (text.isNullOrEmpty()) cs.outline else cs.onSurface,
        )
    }
}

/** 随缘里放太久的心愿：问一句还要不要 */
@Composable
fun MaybeReminder(item: Item, days: Long, onKeep: () -> Unit, onDrop: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Panel(color = cs.secondaryContainer.copy(alpha = 0.6f)) {
        Text("随缘提醒", style = MaterialTheme.typography.labelLarge, color = cs.onSecondaryContainer)
        Spacer(Modifier.height(4.dp))
        Text(
            "「${item.name}」在随缘里放了 ${if (days >= 60) "${days / 30} 个月" else "$days 天"}了，还想要吗？",
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDrop) { Text("不要了", color = cs.error) }
            TextButton(onClick = onKeep) { Text("还想要") }
        }
    }
}
