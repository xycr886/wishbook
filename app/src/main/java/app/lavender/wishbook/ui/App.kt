package app.lavender.wishbook.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.lavender.wishbook.ai.Ai
import app.lavender.wishbook.ai.ChatAi
import app.lavender.wishbook.ai.Planner
import app.lavender.wishbook.data.*
import kotlinx.coroutines.launch

sealed interface Modal {
    data class Edit(val itemId: Long?, val assignMonth: Int? = null) : Modal
    data class Actions(val itemId: Long, val month: Int?) : Modal
    data class Plan(val itemId: Long, val start: Int) : Modal
    data class Buy(val itemId: Long, val month: Int) : Modal
    data class Budget(val month: Int) : Modal
    data class Pick(val month: Int) : Modal
    data class Delete(val itemId: Long) : Modal
}

private data class Tab(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)

private val Tabs = listOf(
    Tab("本月", Icons.Rounded.Home),
    Tab("心愿", Icons.Rounded.Favorite),
    Tab("问 AI", Icons.Rounded.Face),
    Tab("设置", Icons.Rounded.Settings),
)

@Composable
fun WishApp(store: Store, ai: Ai) {
    val data by store.state.collectAsState()
    val aiState by ai.state.collectAsState()
    val chats by ai.chats.state.collectAsState()
    var askAi by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var month by rememberSaveable { mutableIntStateOf(YM.now()) }
    var modal by remember { mutableStateOf<Modal?>(null) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val toast: (String) -> Unit = { msg -> scope.launch { snack.currentSnackbarData?.dismiss(); snack.showSnackbar(msg) } }
    val open: (Modal) -> Unit = { modal = it }
    val undoToast: (String, () -> Unit) -> Unit = { msg, undo ->
        scope.launch {
            snack.currentSnackbarData?.dismiss()
            if (snack.showSnackbar(msg, actionLabel = "撤销", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) undo()
        }
    }

    // 每个月第一次打开时自动生成本月点评（登录好、拿到模型之后）
    LaunchedEffect(aiState.signedIn, aiState.prefs.model) { ai.autoComment(store.state.value, YM.now()) }
    LaunchedEffect(aiState.message) {
        aiState.message?.let { toast(it); ai.consumeMessage() }
    }

    CompositionLocalProvider(LocalSettings provides data.settings) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = 0.dp) {
                Tabs.forEachIndexed { i, t ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i },
                        icon = { Icon(t.icon, contentDescription = null) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
        floatingActionButton = {
            if (tab < 2) {
                FloatingActionButton(
                    onClick = { if (tab == 0) open(Modal.Pick(month)) else open(Modal.Edit(null)) },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = MaterialTheme.shapes.large,
                ) { Icon(Icons.Rounded.Add, contentDescription = "添加") }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad)) {
            when (tab) {
                0 -> HomeScreen(
                    data, month, onMonth = { month = it }, open = open,
                    onToggleSaved = { id -> store.update { it.toggleSaved(id) }; toast("这期已存入 ✓") },
                    aiCard = {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            CommentCard(aiState, month) { ai.comment(store.state.value, month) }
                            if (month == YM.now()) data.staleMaybe()?.let { stale ->
                                MaybeReminder(
                                    stale, stale.maybeDays(System.currentTimeMillis()) ?: 0,
                                    onKeep = { store.update { it.keepMaybe(stale.id) }; toast("好，过一阵再问你") },
                                    onDrop = {
                                        val prev = store.state.value
                                        store.update { it.deleteItem(stale.id) }
                                        undoToast("已删掉「${stale.name}」") { store.replaceAll(prev) }
                                    },
                                )
                            }
                            AiCard(aiState, onStart = { askAi = true }, onCancel = { ai.cancel() })
                        }
                    },
                )
                1 -> ListScreen(data, open)
                2 -> ChatScreen(
                    chats, data, aiState,
                    onSend = { conv, text, img -> ai.chatSend(conv, text, store.state.value, img) },
                    onDecide = { conv, action, yes ->
                        if (!yes) ai.chats.update { it.setAction(conv, action.id) { a -> a.copy(status = ChatAction.REJECTED) } }
                        else {
                            val prev = store.state.value
                            try {
                                store.replaceAll(ChatAi.apply(prev, action, YM.now()))
                                ai.chats.update { it.setAction(conv, action.id) { a -> a.copy(status = ChatAction.ACCEPTED, error = null) } }
                                undoToast("已改好") {
                                    store.replaceAll(prev)
                                    ai.chats.update { it.setAction(conv, action.id) { a -> a.copy(status = ChatAction.PENDING) } }
                                }
                            } catch (e: IllegalArgumentException) {
                                ai.chats.update { it.setAction(conv, action.id) { a -> a.copy(status = ChatAction.FAILED, error = e.message) } }
                            }
                        }
                    },
                    onDelete = { id -> ai.deleteChat(id) },
                    onCancel = { ai.cancel() },
                    imageFile = { ai.imageFile(it) },
                )
                else -> SettingsScreen(store, data, toast) { AiSettingsSection(ai, aiState) }
            }
        }
    }

    ModalHost(store, data, modal, { modal = it }, toast, onNewItem = { id, assignMonth ->
        // 随缘的不安排；开启自动安排时，新心愿交给 AI 统一排；否则走手动安排
        if (store.state.value.item(id)?.isMaybe == true) modal = null
        else if (aiState.signedIn && aiState.prefs.auto && aiState.busy == null) {
            modal = null
            val name = store.state.value.item(id)?.name ?: ""
            ai.plan(store.state.value, assignMonth?.let { "用户刚加了「$name」，想放在${YM.label(it)}" }, newItemId = id)
        } else if (assignMonth != null) modal = Modal.Plan(id, assignMonth) else modal = null
    })

    if (askAi) AiRequestDialog(onDismiss = { askAi = false }) { req ->
        askAi = false
        ai.plan(store.state.value, req)
    }

    aiState.proposal?.let { p ->
        AiProposalSheet(p, onDismiss = { ai.dismissProposal() }) {
            val prev = store.state.value
            store.update { Planner.apply(it, p.changes, YM.now()) }
            ai.dismissProposal()
            undoToast("已按 AI 的建议安排好了") { store.replaceAll(prev) }
        }
    }
    }
}

@Composable
private fun ModalHost(
    store: Store,
    data: AppData,
    modal: Modal?,
    set: (Modal?) -> Unit,
    toast: (String) -> Unit,
    onNewItem: (Long, Int?) -> Unit,
) {
    val close = { set(null) }
    when (val m = modal) {
        null -> {}
        is Modal.Edit -> {
            val item = m.itemId?.let { data.item(it) }
            ItemEditorSheet(data, item, m.assignMonth, close) { draft ->
                val id = store.saveItem(draft)
                if (item == null) onNewItem(id, m.assignMonth) else close()
            }
        }
        is Modal.Actions -> data.item(m.itemId)?.let { ItemActionsSheet(store, data, it, m.month, set, toast) }
        is Modal.Plan -> data.item(m.itemId)?.let { item ->
            PlanSheet(data, item, m.start, close) { start, n ->
                store.update { (if (item.isMaybe) it.setPriority(item.id, Priority.NORMAL) else it).plan(item.id, start, n) }
                close()
                toast(if (n == 1) "已安排到${YM.label(start)}" else "已分 $n 个月安排")
            }
        }
        is Modal.Buy -> data.item(m.itemId)?.let { item ->
            PurchaseDialog(item, m.month, close) { month, price, cur ->
                store.update { it.purchase(item.id, month, price, cur) }
                close()
                toast("买到啦，已记入${YM.label(month)}")
            }
        }
        is Modal.Budget -> {
            val s = data.stats(m.month)
            TextInputDialog(
                title = "${YM.label(m.month)} 的预算",
                initial = moneyInput(s.budget, data.settings.currency),
                numeric = true,
                cur = data.settings.currency,
                onDismiss = close,
                extra = if (s.customBudget) {
                    {
                        TextButton(onClick = { store.update { it.setBudget(m.month, null) }; close() }) {
                            Text("恢复默认（${money(data.settings.defaultBudget)}）")
                        }
                    }
                } else null,
            ) { v ->
                store.update { it.setBudget(m.month, parseMoney(v, it.settings.currency) ?: 0) }
                close()
            }
        }
        is Modal.Pick -> PickSheet(data, m.month, close, onPick = { set(Modal.Plan(it, m.month)) }, onNew = { set(Modal.Edit(null, m.month)) })
        is Modal.Delete -> data.item(m.itemId)?.let { item ->
            AlertDialog(
                onDismissRequest = close,
                title = { Text("删除「${item.name}」？") },
                text = { Text("相关的计划和存入记录也会一起删除。") },
                confirmButton = {
                    TextButton(onClick = { store.update { it.deleteItem(item.id) }; close(); toast("已删除") }) {
                        Text("删除", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = { TextButton(onClick = close) { Text("取消") } },
            )
        }
    }
}
