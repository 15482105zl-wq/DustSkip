package li.gkd.app.notifreader

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 朗读队列 + 去重。模型照 VoiceNotify 的 ttsQueue（LinkedHashMap<utteranceId, 消息> + Mutex），
 * 规则按 CHANGE_LIST.md C4：同一包名+标题+内容 5 秒内重复跳过；上限 5 条，满了丢最旧。
 * 落盘位置：gkd-app/src/androidMain/kotlin/li/gkd/app/notifreader/NotifReaderQueue.kt
 */
class NotifReaderQueue(
    private val maxSize: Int = 5,
    private val dedupWindowMs: Long = 5_000L,
) {
    data class Item(
        val packageName: String,
        val title: String?,
        val text: String?,
        val message: String,
        val postMs: Long,
    )

    private val mutex = Mutex()
    private val items = linkedMapOf<Long, Item>()
    private var lastId = 0L

    /** 入队；返回 utteranceId。重复或空消息返回 null（调用方不朗读）。 */
    suspend fun enqueue(item: Item): Long? {
        if (item.message.isBlank()) return null
        return mutex.withLock {
            val duplicate = items.values.any {
                it.packageName == item.packageName &&
                    it.title == item.title &&
                    it.text == item.text &&
                    item.postMs >= it.postMs &&
                    item.postMs - it.postMs < dedupWindowMs
            }
            if (duplicate) return@withLock null
            while (items.size >= maxSize) {
                items.remove(items.keys.first())
            }
            val id = ++lastId
            items[id] = item
            id
        }
    }

    suspend fun remove(id: Long): Item? = mutex.withLock { items.remove(id) }

    /** 清空队列，返回被清掉的项（供“停止朗读”记日志用）。 */
    suspend fun clear(): List<Item> = mutex.withLock { items.values.toList().also { items.clear() } }

    suspend fun isEmpty(): Boolean = mutex.withLock { items.isEmpty() }

    suspend fun snapshot(): List<Item> = mutex.withLock { items.values.toList() }
}
