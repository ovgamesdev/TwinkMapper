package app.twinkmapper.core

/** Отмена и возврат: хранит состояния до каждого действия. */
class History<T>(private val limit: Int = 100) {
    private val past = ArrayDeque<T>()
    private val future = ArrayDeque<T>()
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    fun record(before: T) {
        past.addLast(before)
        if (past.size > limit) past.removeFirst()
        future.clear()
    }

    fun undo(now: T): T? = past.removeLastOrNull()?.also { future.addLast(now) }
    fun redo(now: T): T? = future.removeLastOrNull()?.also { past.addLast(now) }
    fun clear() { past.clear(); future.clear() }
}
