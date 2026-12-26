package io.github.owentourlamain.todo.storage

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.github.owentourlamain.todo.core.Behaviour
import io.github.owentourlamain.todo.core.Completion
import io.github.owentourlamain.todo.core.CompletionKind
import io.github.owentourlamain.todo.core.Due
import io.github.owentourlamain.todo.core.Interval
import io.github.owentourlamain.todo.core.Store
import io.github.owentourlamain.todo.core.Task
import io.github.owentourlamain.todo.core.TaskStatus
import io.github.owentourlamain.todo.core.Waiting
import io.github.owentourlamain.todo.core.routineAsRepeat
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import org.json.JSONObject

/**
 * Tasks in a SQLite database on the phone. Times are milliseconds since 1970, in UTC.
 *
 * Deleting and undoing only mark a row, as on the server. `zone` is only for bringing older
 * databases up to date.
 */
class SqliteStore(context: Context, zone: ZoneId) : Store {
    private val helper = Helper(context, zone)
    private val db get() = helper.writableDatabase

    override fun tasks(): List<Task> =
        db.query("SELECT * FROM tasks WHERE deleted_at IS NULL ORDER BY next_due IS NULL, next_due, created_at, id", ::task)

    override fun task(id: UUID): Task? =
        db.query("SELECT * FROM tasks WHERE id = ? AND deleted_at IS NULL", ::task, "$id").firstOrNull()

    override fun save(task: Task) {
        db.replaceOrThrow("tasks", null, values(task))
    }

    override fun deleteTask(id: UUID, at: Instant) = mark("tasks", "deleted_at", id, at)

    override fun history(taskId: UUID, limit: Int?): List<Completion> = db.query(
        "SELECT * FROM completions WHERE task_id = ? AND undone_at IS NULL ORDER BY at DESC, id DESC LIMIT ${limit ?: -1}",
        ::completion,
        "$taskId",
    )

    override fun historySince(since: Instant): List<Completion> = db.query(
        "SELECT * FROM completions WHERE at >= ${since.toEpochMilli()} AND undone_at IS NULL ORDER BY at DESC, id DESC",
        ::completion,
    )

    override fun add(entry: Completion) {
        db.insertOrThrow("completions", null, values(entry))
    }

    override fun undo(entryId: UUID, at: Instant) = mark("completions", "undone_at", entryId, at)

    override fun <T> transaction(work: () -> T): T {
        db.beginTransaction()
        try {
            return work().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    fun backup() = transaction { Backup(tasks(), tasks().flatMap { history(it.id) }) }

    /** Put back everything from a backup, instead of what is here now. */
    fun restore(backup: Backup) = transaction {
        db.delete("completions", null, null)
        db.delete("tasks", null, null)
        backup.tasks.forEach(::save)
        backup.history.forEach(::add)
    }

    private fun mark(table: String, column: String, id: UUID, at: Instant) {
        db.update(table, ContentValues().apply { put(column, at.toEpochMilli()) }, "id = ?", arrayOf("$id"))
    }

    private fun values(task: Task) = ContentValues().apply {
        put("id", "${task.id}")
        put("title", task.title)
        put("notes", task.notes)
        put("behaviour", task.behaviour.code)
        put("status", task.status.code)
        put("trigger_json", task.trigger?.let { "${triggerToJson(it)}" })
        put("next_due", task.due?.at?.toEpochMilli())
        put("next_due_all_day", task.due?.allDay ?: false)
        put("last_done_at", task.lastDoneAt?.toEpochMilli())
        put("show_days_before", task.showDaysBefore)
        put("important", task.important)
        put("asap", task.asap)
        put("fixed_date", task.fixedDate)
        put("next_step", task.nextStep)
        put("waiting_reason", task.waiting?.reason)
        put("waiting_until", task.waiting?.until?.toEpochMilli())
        put("created_at", task.createdAt.toEpochMilli())
        put("updated_at", task.updatedAt.toEpochMilli())
    }

    private fun task(row: Cursor): Task {
        val status = TaskStatus.entries.first { it.code == row.text("status") }
        return Task(
            id = UUID.fromString(row.text("id")),
            title = row.text("title")!!,
            notes = row.text("notes"),
            behaviour = Behaviour.entries.first { it.code == row.text("behaviour") },
            status = status,
            createdAt = row.instant("created_at")!!,
            updatedAt = row.instant("updated_at")!!,
            trigger = row.text("trigger_json")?.let { triggerFromJson(JSONObject(it)) },
            due = row.due("next_due"),
            lastDoneAt = row.instant("last_done_at"),
            showDaysBefore = row.number("show_days_before")?.toInt(),
            important = row.number("important") == 1L,
            asap = row.number("asap") == 1L,
            fixedDate = row.number("fixed_date") == 1L,
            nextStep = row.text("next_step"),
            waiting = if (status == TaskStatus.WAITING) Waiting(row.text("waiting_reason"), row.instant("waiting_until")) else null,
        )
    }

    private fun values(entry: Completion) = ContentValues().apply {
        put("id", "${entry.id}")
        put("task_id", "${entry.taskId}")
        put("kind", entry.kind.code)
        put("at", entry.at.toEpochMilli())
        put("note", entry.note)
        put("due", entry.due?.at?.toEpochMilli())
        put("due_all_day", entry.due?.allDay ?: false)
    }

    private fun completion(row: Cursor) = Completion(
        id = UUID.fromString(row.text("id")),
        taskId = UUID.fromString(row.text("task_id")),
        kind = CompletionKind.entries.first { it.code == row.text("kind") },
        at = row.instant("at")!!,
        note = row.text("note"),
        due = row.due("due"),
    )

}

private fun <T> SQLiteDatabase.query(sql: String, read: (Cursor) -> T, vararg arguments: String): List<T> =
    rawQuery(sql, arguments).use { cursor -> buildList { while (cursor.moveToNext()) add(read(cursor)) } }

private fun Cursor.text(name: String): String? = getColumnIndexOrThrow(name).let { if (isNull(it)) null else getString(it) }

private fun Cursor.number(name: String): Long? = getColumnIndexOrThrow(name).let { if (isNull(it)) null else getLong(it) }

private fun Cursor.instant(name: String): Instant? = number(name)?.let(Instant::ofEpochMilli)

private fun Cursor.due(name: String): Due? = instant(name)?.let { Due(it, number("${name}_all_day") == 1L) }

/** Makes the tables. To change them later, add 1 to VERSION and the change to `onUpgrade`. */
private class Helper(context: Context, private val zone: ZoneId) : SQLiteOpenHelper(context, "todo.db", null, VERSION) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE tasks (
                id TEXT NOT NULL PRIMARY KEY,
                title TEXT NOT NULL,
                notes TEXT,
                behaviour TEXT NOT NULL,
                status TEXT NOT NULL,
                trigger_json TEXT,
                next_due INTEGER,
                next_due_all_day INTEGER NOT NULL,
                last_done_at INTEGER,
                show_days_before INTEGER,
                important INTEGER NOT NULL,
                asap INTEGER NOT NULL,
                fixed_date INTEGER NOT NULL,
                next_step TEXT,
                waiting_reason TEXT,
                waiting_until INTEGER,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                deleted_at INTEGER
            )
            """,
        )
        db.execSQL(
            """
            CREATE TABLE completions (
                id TEXT NOT NULL PRIMARY KEY,
                task_id TEXT NOT NULL,
                kind TEXT NOT NULL,
                at INTEGER NOT NULL,
                note TEXT,
                due INTEGER,
                due_all_day INTEGER NOT NULL,
                undone_at INTEGER
            )
            """,
        )
        db.execSQL("CREATE INDEX completions_by_task ON completions (task_id, at)")
        db.execSQL("CREATE INDEX completions_by_time ON completions (at)")
    }

    /** Android does this in a transaction, so it either all happens or none of it. */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) toVersion2(db)
    }

    /** Adds ASAP, and turns routines into tasks that repeat after they were last done. */
    private fun toVersion2(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE tasks ADD COLUMN asap INTEGER NOT NULL DEFAULT 0")
        val routines = db.query("SELECT * FROM tasks WHERE behaviour = 'habit'", { row ->
            val interval = Interval.parse(row.text("target_interval")!!)
            row.text("id")!! to routineAsRepeat(interval, row.instant("last_done_at"), row.instant("created_at")!!, zone)
        })
        for ((id, repeat) in routines) {
            val (trigger, due) = repeat
            val values = ContentValues().apply {
                put("behaviour", Behaviour.RECURRING.code)
                put("trigger_json", "${triggerToJson(trigger)}")
                put("next_due", due.at.toEpochMilli())
                put("next_due_all_day", due.allDay)
                putNull("target_interval") // nothing uses this column any more
            }
            db.update("tasks", values, "id = ?", arrayOf(id))
        }
    }

    private companion object {
        const val VERSION = 2
    }
}
