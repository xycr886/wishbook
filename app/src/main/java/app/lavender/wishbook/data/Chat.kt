package app.lavender.wishbook.data

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.io.File

/**
 * AI 提议的一项修改。用户点「是」才会改数据。
 * kind：add 新增 / update 修改 / delete 删除 / plan 安排（months = 0 表示取消安排）
 * 金额 price 是正常写法的数字（例如 2480 日元、19.99 美元），货币见 currency。
 */
@Serializable
data class ChatAction(
    val id: Long,
    val kind: String,
    val itemId: Long? = null,
    val name: String? = null,
    val price: Double? = null,
    val currency: String? = null,
    val priority: Int? = null,
    val category: String? = null,
    val note: String? = null,
    val startMonth: Int? = null,
    val months: Int? = null,
    val reason: String = "",
    /** pending 待定 / accepted 已同意 / rejected 已拒绝 / failed 没能执行 */
    val status: String = PENDING,
    val error: String? = null,
) {
    companion object {
        const val PENDING = "pending"
        const val ACCEPTED = "accepted"
        const val REJECTED = "rejected"
        const val FAILED = "failed"
    }
}

/** role：user 用户 / assistant AI / error 出错提示（只给用户看，不发给 AI） */
@Serializable
data class ChatMessage(
    val id: Long,
    val role: String,
    val text: String,
    val actions: List<ChatAction> = emptyList(),
    /** 已经压进摘要，不再原样发给 AI（界面上照常显示） */
    val summarized: Boolean = false,
    val at: Long = 0,
    /** 附带的图片，存在 files/chat_images/ 下的文件名 */
    val image: String? = null,
)

@Serializable
data class Conversation(
    val id: Long,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    /** 较早对话的摘要（上下文压缩的结果） */
    val summary: String = "",
    val messages: List<ChatMessage> = emptyList(),
)

@Serializable
data class ChatBook(
    val nextId: Long = 1,
    val conversations: List<Conversation> = emptyList(),
) {
    fun conv(id: Long) = conversations.firstOrNull { it.id == id }

    /** 最近聊过的在前 */
    val sorted get() = conversations.sortedByDescending { it.updatedAt }

    fun newConversation(title: String, now: Long): Pair<ChatBook, Long> {
        val c = Conversation(nextId, title.trim().replace('\n', ' ').take(20).ifBlank { "新对话" }, now, now)
        return copy(nextId = nextId + 1, conversations = conversations + c) to c.id
    }

    fun update(id: Long, f: (Conversation) -> Conversation) =
        copy(conversations = conversations.map { if (it.id == id) f(it) else it })

    fun addMessage(convId: Long, role: String, text: String, actions: List<ChatAction> = emptyList(), now: Long, image: String? = null): ChatBook {
        var next = nextId
        val msg = ChatMessage(next++, role, text, actions.map { it.copy(id = next++) }, at = now, image = image)
        return copy(nextId = next).update(convId) { it.copy(messages = it.messages + msg, updatedAt = now) }
    }

    fun setAction(convId: Long, actionId: Long, f: (ChatAction) -> ChatAction) = update(convId) { c ->
        c.copy(messages = c.messages.map { m ->
            if (m.actions.none { it.id == actionId }) m else m.copy(actions = m.actions.map { if (it.id == actionId) f(it) else it })
        })
    }

    fun delete(id: Long) = copy(conversations = conversations.filterNot { it.id == id })
}

/** 对话记录单独存一个文件：不进导出的备份，也不进系统云备份（见 res/xml 的备份规则）。 */
class ChatStore private constructor(context: Context) {
    private val file = AtomicFile(File(context.filesDir, FILE))
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    private val _state = MutableStateFlow(load())
    val state: StateFlow<ChatBook> = _state

    private fun load(): ChatBook {
        if (!file.baseFile.exists()) return ChatBook()
        return runCatching { JsonFmt.decodeFromString<ChatBook>(String(file.readFully())) }.getOrElse { ChatBook() }
    }

    fun update(f: (ChatBook) -> ChatBook) {
        _state.update(f)
        io.launch {
            synchronized(lock) {
                val bytes = JsonFmt.encodeToString(ChatBook.serializer(), _state.value).toByteArray()
                val out = file.startWrite()
                try { out.write(bytes); file.finishWrite(out) } catch (e: Exception) { file.failWrite(out) }
            }
        }
    }

    companion object {
        const val FILE = "chats.json"
        const val IMAGES = "chat_images"
        @Volatile private var inst: ChatStore? = null
        fun get(c: Context): ChatStore = inst ?: synchronized(this) {
            inst ?: ChatStore(c.applicationContext).also { inst = it }
        }
    }
}
