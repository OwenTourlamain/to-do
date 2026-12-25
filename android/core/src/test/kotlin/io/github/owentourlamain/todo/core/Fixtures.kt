package io.github.owentourlamain.todo.core

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

val LONDON: ZoneId = ZoneId.of("Europe/London")
val NOW: Instant = Instant.parse("2026-12-24T15:00:00Z") // a Thursday

fun fixture(name: String) = JSONObject(File(System.getProperty("fixtures"), name).readText())

fun JSONObject.cases(group: String): List<JSONObject> = getJSONArray(group).map { it as JSONObject }

fun JSONObject.text(name: String): String? = if (isNull(name)) null else getString(name)

fun JSONObject.instant(name: String): Instant? = text(name)?.let(Instant::parse)

/** Keeps tasks in memory, with the same ordering as the real one. */
class MemoryStore : Store {
    private var tasks = mapOf<UUID, Task>()
    private var entries = listOf<Completion>()

    override fun tasks() = tasks.values.sortedWith(
        compareBy<Task> { it.due == null }.thenBy { it.due?.at }.thenBy { it.createdAt }.thenBy { it.id },
    )
    override fun task(id: UUID) = tasks[id]
    override fun save(task: Task) { tasks = tasks + (task.id to task) }
    override fun deleteTask(id: UUID, at: Instant) { tasks = tasks - id }
    override fun history(taskId: UUID, limit: Int?) =
        newestFirst(entries.filter { it.taskId == taskId }).let { if (limit == null) it else it.take(limit) }
    override fun historySince(since: Instant) = newestFirst(entries.filter { it.at >= since })
    override fun add(entry: Completion) { entries = entries + entry }
    override fun undo(entryId: UUID, at: Instant) { entries = entries.filter { it.id != entryId } }
    override fun <T> transaction(work: () -> T): T {
        val before = tasks to entries
        try {
            return work()
        } catch (error: Throwable) {
            tasks = before.first
            entries = before.second
            throw error
        }
    }

    private fun newestFirst(found: List<Completion>) =
        found.sortedWith(compareByDescending<Completion> { it.at }.thenByDescending { it.id })
}
