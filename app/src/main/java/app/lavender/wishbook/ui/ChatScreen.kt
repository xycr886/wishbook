package app.lavender.wishbook.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lavender.wishbook.ai.AiState
import app.lavender.wishbook.ai.Busy
import app.lavender.wishbook.ai.ChatAi
import app.lavender.wishbook.data.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 新对话（还没发第一条消息）用这个 id */
private const val NEW = -1L

/**
 * 「问问 AI」页：对话列表 ↔ 单个对话。
 * onSend 返回实际的对话 id（新对话发出第一条后才建立）。
 */
@Composable
fun ChatScreen(
    book: ChatBook,
    data: AppData,
    ai: AiState,
    onSend: (Long?, String) -> Long?,
    onDecide: (Long, ChatAction, Boolean) -> Unit,
    onDelete: (Long) -> Unit,
    onCancel: () -> Unit,
) {
    var open by rememberSaveable { mutableStateOf<Long?>(null) }
    val current = open
    if (current == null) {
        ChatList(book, ai, onOpen = { open = it }, onDelete = onDelete)
    } else {
        val conv = book.conv(current)
        if (current != NEW && conv == null) {
            LaunchedEffect(current) { open = null }
            return
        }
        ChatView(
            conv, data, ai,
            onBack = { open = null },
            onSend = { text -> onSend(conv?.id, text)?.let { open = it } },
            onDecide = { a, yes -> conv?.let { onDecide(it.id, a, yes) } },
            onCancel = onCancel,
        )
    }
}

private val DateFmt = DateTimeFormatter.ofPattern("M月d日 HH:mm")
private fun time(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DateFmt)

@Composable
private fun ChatList(book: ChatBook, ai: AiState, onOpen: (Long) -> Unit, onDelete: (Long) -> Unit) {
    val cs = MaterialTheme.colorScheme
    var confirm by remember { mutableStateOf<Conversation?>(null) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text("问问 AI", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
        }
        item {
            Text(
                "说说想买什么、拿来做什么，或者让 AI 帮你看看哪些没必要买。AI 想改清单时会先问你，点「是」才会改。",
                style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        item {
            if (!ai.signedIn) {
                Panel(color = cs.secondaryContainer) {
                    Text("先在「设置 → AI 助手」里登录 ChatGPT，就可以开始聊了。", style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                Button(onClick = { onOpen(NEW) }, modifier = Modifier.fillMaxWidth().height(48.dp), shape = MaterialTheme.shapes.large) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("新对话")
                }
            }
        }
        if (book.conversations.isNotEmpty()) item { SectionHeader("聊过的") }
        items(book.sorted, key = { it.id }) { c ->
            Panel(onClick = { onOpen(c.id) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(c.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(2.dp))
                        val last = c.messages.lastOrNull { it.role != "error" }?.text.orEmpty().replace('\n', ' ')
                        Text(
                            time(c.updatedAt) + if (last.isNotEmpty()) " · $last" else "",
                            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (ai.chatConv == c.id) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    else IconButton(onClick = { confirm = c }) { Icon(Icons.Rounded.Delete, contentDescription = "删除对话", tint = cs.outline) }
                }
            }
        }
    }
    confirm?.let { c ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("删除这段对话？") },
            text = { Text("「${c.title}」的聊天记录会被删掉，已经改好的清单不受影响。") },
            confirmButton = { TextButton(onClick = { onDelete(c.id); confirm = null }) { Text("删除", color = cs.error) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun ChatView(
    conv: Conversation?,
    data: AppData,
    ai: AiState,
    onBack: () -> Unit,
    onSend: (String) -> Unit,
    onDecide: (ChatAction, Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var text by rememberSaveable { mutableStateOf("") }
    val messages = conv?.messages.orEmpty()
    val waiting = ai.busy == Busy.CHAT && conv != null && ai.chatConv == conv.id
    val list = rememberLazyListState()
    LaunchedEffect(messages.size, waiting) {
        val n = messages.size + (if (waiting) 1 else 0) + (if (conv?.summary.isNullOrBlank()) 0 else 1)
        if (n > 0) list.animateScrollToItem(n - 1)
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回") }
            Text(
                conv?.title ?: "新对话", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
        }
        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (messages.isEmpty()) item {
                Text(
                    "比如：\n· 想给我爸买一套江户切子，两万日元左右，十二月要\n· 帮我看看清单里哪些没必要买\n· 这个月还能买什么？",
                    style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(4.dp),
                )
            }
            if (conv != null && conv.summary.isNotBlank()) item(key = "summary") {
                Text(
                    "较早的对话已经压缩成摘要，AI 记得要点。",
                    style = MaterialTheme.typography.labelSmall, color = cs.outline,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
            items(messages, key = { it.id }) { m -> MessageBubble(m, data, waiting, onDecide) }
            if (waiting) item(key = "waiting") {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("正在想…", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f))
                    TextButton(onClick = onCancel) { Text("停下") }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().background(cs.surfaceContainerLow).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                text, { text = it.take(2000) },
                placeholder = { Text(if (ai.signedIn) "说点什么…" else "先登录 ChatGPT") },
                enabled = ai.signedIn,
                maxLines = 5,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            FilledIconButton(
                onClick = { onSend(text); text = "" },
                enabled = ai.signedIn && ai.busy == null && text.isNotBlank(),
            ) { Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "发送") }
        }
    }
}

@Composable
private fun MessageBubble(m: ChatMessage, data: AppData, busy: Boolean, onDecide: (ChatAction, Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val mine = m.role == "user"
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        if (m.text.isNotBlank()) {
            val bg = when (m.role) { "user" -> cs.primaryContainer; "error" -> cs.errorContainer; else -> cs.surfaceContainerLow }
            val fg = when (m.role) { "user" -> cs.onPrimaryContainer; "error" -> cs.onErrorContainer; else -> cs.onSurface }
            SelectionContainer {
                Text(
                    m.text, style = MaterialTheme.typography.bodyLarge, color = fg,
                    modifier = Modifier
                        .widthIn(max = 320.dp)
                        .clip(RoundedCornerShape(18.dp, 18.dp, if (mine) 4.dp else 18.dp, if (mine) 18.dp else 4.dp))
                        .background(bg)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
        if (m.actions.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Column(Modifier.widthIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                m.actions.forEach { a -> ActionCard(a, data, busy, onDecide) }
                val pending = m.actions.filter { it.status == ChatAction.PENDING }
                if (pending.size > 1) {
                    TextButton(onClick = { pending.forEach { onDecide(it, true) } }, enabled = !busy) { Text("全部同意（${pending.size} 项）") }
                }
            }
        }
    }
}

@Composable
private fun ActionCard(a: ChatAction, data: AppData, busy: Boolean, onDecide: (ChatAction, Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Panel(color = if (a.kind == "delete") cs.errorContainer.copy(alpha = 0.35f) else cs.secondaryContainer.copy(alpha = 0.6f)) {
        Text(ChatAi.describe(a, data), style = MaterialTheme.typography.titleSmall)
        if (a.reason.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(a.reason, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        Spacer(Modifier.height(6.dp))
        when (a.status) {
            ChatAction.PENDING -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OutlinedButton(onClick = { onDecide(a, false) }, enabled = !busy) { Text("否") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { onDecide(a, true) }, enabled = !busy) { Text("是") }
            }
            ChatAction.ACCEPTED -> Text("已同意 ✓", style = MaterialTheme.typography.labelMedium, color = cs.primary)
            ChatAction.REJECTED -> Text("已拒绝", style = MaterialTheme.typography.labelMedium, color = cs.outline)
            else -> Text("没能执行：${a.error ?: ""}", style = MaterialTheme.typography.labelMedium, color = cs.error)
        }
    }
}
