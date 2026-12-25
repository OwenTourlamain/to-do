package io.github.owentourlamain.todo.core

import java.time.Instant
import java.util.UUID

/** Where tasks are kept. Deleted tasks and undone entries are never returned. */
interface Store {
    /** Soonest due first, then undated ones, oldest first. */
    fun tasks(): List<Task>
    fun task(id: UUID): Task?
    fun save(task: Task)
    fun deleteTask(id: UUID, at: Instant)

    /** Newest first. */
    fun history(taskId: UUID, limit: Int? = null): List<Completion>

    /** Everything done from `since` on, newest first. */
    fun historySince(since: Instant): List<Completion>
    fun add(entry: Completion)
    fun undo(entryId: UUID, at: Instant)

    /** Do all of `work`, or none of it if it throws. */
    fun <T> transaction(work: () -> T): T
}
