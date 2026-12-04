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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.OffsetDateTime

val JsonFmt = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
private val JsonPretty = Json(from = JsonFmt) { prettyPrint = true }

/** 全部数据放在一个 JSON 文件里，内存中是不可变的 AppData，每次修改后原子写回。 */
class Store private constructor(context: Context) {
    private val dir = context.filesDir
    private val file = AtomicFile(File(dir, "wishbook.json"))
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    private val _state = MutableStateFlow(load())
    val state: StateFlow<AppData> = _state

    private fun load(): AppData {
        if (!file.baseFile.exists()) return AppData()
        return try {
            JsonFmt.decodeFromString<AppData>(String(file.readFully())).sanitized()
        } catch (e: Exception) {
            // 文件损坏时先留一份，避免被空数据覆盖后无法找回
            runCatching { file.baseFile.copyTo(File(dir, "wishbook.broken.json"), overwrite = true) }
            AppData()
        }
    }

    fun update(f: (AppData) -> AppData) {
        _state.update(f)
        io.launch {
            synchronized(lock) {
                // 总是写入最新状态，因此多次写入的先后顺序无所谓
                val bytes = JsonFmt.encodeToString(AppData.serializer(), _state.value).toByteArray()
                val out = file.startWrite()
                try {
                    out.write(bytes); file.finishWrite(out)
                } catch (e: Exception) {
                    file.failWrite(out)
                }
            }
        }
    }

    fun saveItem(draft: Item): Long {
        var id = draft.id
        update { d -> d.upsertItem(draft).also { id = it.second }.first }
        return id
    }

    fun exportJson(): String = JsonPretty.encodeToString(
        AppData.serializer(),
        _state.value.copy(exportedAt = OffsetDateTime.now().withNano(0).toString()),
    )

    /** 解析并校验备份；不合法时抛出带中文说明的异常。 */
    fun parseBackup(text: String): AppData {
        val obj = try { JsonFmt.parseToJsonElement(text).jsonObject } catch (e: Exception) {
            throw IllegalArgumentException("不是有效的 JSON 文件")
        }
        if ("items" !in obj || "schemaVersion" !in obj) throw IllegalArgumentException("这不是心愿簿的备份文件")
        val v = obj["schemaVersion"]!!.jsonPrimitive.int
        if (v > AppData.SCHEMA_VERSION) throw IllegalArgumentException("备份来自更新版本的心愿簿，请先升级")
        return try { JsonFmt.decodeFromJsonElement(AppData.serializer(), obj).sanitized() } catch (e: Exception) {
            throw IllegalArgumentException("备份内容有损坏")
        }
    }

    fun replaceAll(d: AppData) = update { d }

    companion object {
        @Volatile private var inst: Store? = null
        fun get(c: Context): Store = inst ?: synchronized(this) {
            inst ?: Store(c.applicationContext).also { inst = it }
        }
    }
}
