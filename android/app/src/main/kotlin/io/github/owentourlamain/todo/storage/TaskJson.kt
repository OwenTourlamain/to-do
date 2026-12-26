package io.github.owentourlamain.todo.storage

import io.github.owentourlamain.todo.core.Behaviour
import io.github.owentourlamain.todo.core.Completion
import io.github.owentourlamain.todo.core.CompletionKind
import io.github.owentourlamain.todo.core.Due
import io.github.owentourlamain.todo.core.Interval
import io.github.owentourlamain.todo.core.Task
import io.github.owentourlamain.todo.core.TaskStatus
import io.github.owentourlamain.todo.core.Trigger
import io.github.owentourlamain.todo.core.Waiting
import io.github.owentourlamain.todo.core.clock
import io.github.owentourlamain.todo.core.routineAsRepeat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/*
 * Tasks as JSON, for the copies that people save. The names are the server's, so that a copy
 * can be loaded into one later.
 */

private const val FORMAT = "todo-backup"
private const val VERSION = 2

/** What version 1 called a task that repeats a while after it was last done. */
private const val ROUTINE = "habit"

/** Everything there is to keep. */
class Backup(val tasks: List<Task>, val history: List<Completion>)

fun Backup.toJson(now: Instant): String = JSONObject()
    .put("format", FORMAT)
    .put("version", VERSION)
    .put("saved_at", "$now")
    .put("tasks", JSONArray(tasks.map(::taskToJson)))
    .put("completions", JSONArray(history.map(::completionToJson)))
    .toString(2)

/** Throws an exception of some kind if the text is not a backup that this version can read. */
fun readBackup(text: String, zone: ZoneId): Backup {
    val json = JSONObject(text)
    require(json.getString("format") == FORMAT && json.getInt("version") in 1..VERSION) { "not a backup" }
    val backup = Backup(
        tasks = json.getJSONArray("tasks").objects().map { taskFromJson(it, zone) },
        history = json.getJSONArray("completions").objects().map(::completionFromJson),
    )
    val ids = backup.tasks.map { it.id }.toSet()
    require(ids.size == backup.tasks.size && backup.history.all { it.taskId in ids }) { "the backup is damaged" }
    return backup
}

fun triggerToJson(trigger: Trigger): JSONObject {
    val (kind, config) = when (trigger) {
        is Trigger.At -> "at" to JSONObject().put("date", "${trigger.date}").putOpt("time", trigger.time?.clock)
        is Trigger.AfterCompletion ->
            "after_completion" to JSONObject().put("interval", "${trigger.interval}").putOpt("time", trigger.time?.clock)
        is Trigger.Schedule -> {
            val times = JSONArray(trigger.times.map { it.clock }).takeIf { trigger.times.isNotEmpty() }
            "schedule" to JSONObject().put("rrule", trigger.rule).put("start", "${trigger.start}").putOpt("times", times)
        }
    }
    return JSONObject().put("kind", kind).put("config", config).put("timezone", trigger.zone.id)
}

fun triggerFromJson(json: JSONObject): Trigger {
    val config = json.getJSONObject("config")
    val zone = ZoneId.of(json.getString("timezone"))
    val time = config.text("time")?.let(LocalTime::parse)
    return when (val kind = json.getString("kind")) {
        "at" -> Trigger.At(LocalDate.parse(config.getString("date")), time, zone)
        "after_completion" -> Trigger.AfterCompletion(Interval.parse(config.getString("interval")), time, zone)
        "schedule" -> Trigger.Schedule(
            config.getString("rrule"),
            LocalDate.parse(config.getString("start")),
            zone,
            config.optJSONArray("times")?.let { times -> List(times.length()) { LocalTime.parse(times.getString(it)) } }.orEmpty(),
        )
        else -> throw IllegalArgumentException("not a supported trigger: $kind")
    }
}

private fun taskToJson(task: Task) = JSONObject()
    .put("id", "${task.id}")
    .put("title", task.title)
    .putOpt("notes", task.notes)
    .put("behaviour", task.behaviour.code)
    .put("status", task.status.code)
    .put("created_at", "${task.createdAt}")
    .put("updated_at", "${task.updatedAt}")
    .put("triggers", JSONArray(listOfNotNull(task.trigger).map(::triggerToJson)))
    .putDue("next_due", task.due)
    .putOpt("last_done_at", task.lastDoneAt?.toString())
    .putOpt("show_days_before", task.showDaysBefore)
    .put("important", task.important)
    .put("asap", task.asap)
    .put("fixed_date", task.fixedDate)
    .putOpt("next_step", task.nextStep)
    .putOpt("waiting", task.waiting?.let { JSONObject().putOpt("reason", it.reason).putOpt("until", it.until?.toString()) })

private fun taskFromJson(json: JSONObject, zone: ZoneId): Task {
    if (json.getString("behaviour") != ROUTINE) return anyTaskFromJson(json, json.getString("behaviour"))
    val task = anyTaskFromJson(json, Behaviour.RECURRING.code)
    val (trigger, due) = routineAsRepeat(Interval.parse(json.getString("target_interval")), task.lastDoneAt, task.createdAt, zone)
    return task.copy(trigger = trigger, due = due)
}

private fun anyTaskFromJson(json: JSONObject, behaviour: String) = Task(
    id = UUID.fromString(json.getString("id")),
    title = json.getString("title"),
    notes = json.text("notes"),
    behaviour = Behaviour.entries.first { it.code == behaviour },
    status = TaskStatus.entries.first { it.code == json.getString("status") },
    createdAt = Instant.parse(json.getString("created_at")),
    updatedAt = Instant.parse(json.getString("updated_at")),
    trigger = json.getJSONArray("triggers").objects().map(::triggerFromJson).singleOrNull(),
    due = json.due("next_due"),
    lastDoneAt = json.instant("last_done_at"),
    showDaysBefore = if (json.isNull("show_days_before")) null else json.getInt("show_days_before"),
    important = json.getBoolean("important"),
    asap = json.optBoolean("asap"),
    fixedDate = json.getBoolean("fixed_date"),
    nextStep = json.text("next_step"),
    waiting = json.optJSONObject("waiting")?.let { Waiting(it.text("reason"), it.instant("until")) },
)

private fun completionToJson(entry: Completion) = JSONObject()
    .put("id", "${entry.id}")
    .put("task_id", "${entry.taskId}")
    .put("kind", entry.kind.code)
    .put("source", "app")
    .put("at", "${entry.at}")
    .putOpt("note", entry.note)
    .putDue("due", entry.due)

private fun completionFromJson(json: JSONObject) = Completion(
    id = UUID.fromString(json.getString("id")),
    taskId = UUID.fromString(json.getString("task_id")),
    kind = CompletionKind.entries.first { it.code == json.getString("kind") },
    at = Instant.parse(json.getString("at")),
    note = json.text("note"),
    due = json.due("due"),
)

private fun JSONObject.putDue(name: String, due: Due?): JSONObject =
    if (due == null) this else put(name, "${due.at}").put("${name}_all_day", due.allDay)

private fun JSONObject.due(name: String) = instant(name)?.let { Due(it, getBoolean("${name}_all_day")) }

private fun JSONObject.text(name: String): String? = if (isNull(name)) null else getString(name)

private fun JSONObject.instant(name: String): Instant? = text(name)?.let(Instant::parse)

private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)
