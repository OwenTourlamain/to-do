package io.github.owentourlamain.todo.reminders

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import io.github.owentourlamain.todo.MainActivity
import io.github.owentourlamain.todo.R
import io.github.owentourlamain.todo.core.Overview
import io.github.owentourlamain.todo.core.Reminder
import io.github.owentourlamain.todo.core.ReminderPlan
import io.github.owentourlamain.todo.core.Task
import io.github.owentourlamain.todo.core.Tasks
import io.github.owentourlamain.todo.core.describeReminder
import io.github.owentourlamain.todo.storage.Settings
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

const val EXTRA_TASK = "task"
const val EXTRA_DUE = "due"
const val ACTION_CHECK = "io.github.owentourlamain.todo.CHECK"
const val ACTION_DONE = "io.github.owentourlamain.todo.DONE"
const val ACTION_TOMORROW = "io.github.owentourlamain.todo.TOMORROW"

private const val EXTRA_VERSION = "io.github.owentourlamain.todo.VERSION"
private const val TIMED = "timed"
private const val DAILY = "daily"
private const val GROUP = "due"
private const val TASK_NOTIFICATION = 1 // each has its task's id as its tag
private const val SUMMARY_NOTIFICATION = 2

/**
 * Notifications about tasks, with Android's own alarms and notifications.
 *
 * One alarm is set at a time, for the next reminder. When it goes off, or whenever else this is
 * asked to look, everything that has come up since the last look is shown.
 */
class Reminders(private val context: Context, private val tasks: Tasks, private val settings: Settings) {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)

    init {
        // Two channels, so that Android's settings can treat them differently.
        notifications.createNotificationChannels(
            listOf(
                NotificationChannel(TIMED, "Tasks with a time", NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(DAILY, "Whole days and routines", NotificationManager.IMPORTANCE_DEFAULT),
            ),
        )
    }

    /** Has the person let this app notify them? */
    fun allowed() = notifications.areNotificationsEnabled()

    /** Notify about what has come up, and set the alarm for what comes next. */
    fun check() {
        val now = Instant.now().truncatedTo(ChronoUnit.MILLIS)
        val ready = if (settings.notify) plan(now).ready(now) else emptyList()
        settings.remindersChecked = now
        clearOld()
        if (ready.isNotEmpty() && allowed()) show(ready, Overview(tasks, now))
        setNextAlarm()
    }

    /** After a change to a task: take away what is no longer news, and set the alarm again. */
    fun update() {
        clearOld()
        setNextAlarm()
    }

    private fun setNextAlarm() {
        val next = if (settings.notify) plan(Instant.now()).next() else null
        if (next == null) alarms.cancel(alarm()) else setAlarm(next)
    }

    /** After a change to the settings: only remind of what comes up from now on. */
    fun restart() {
        settings.remindersChecked = Instant.now()
        update()
    }

    /** If the clock was put back, the last look can seem to be in the future. */
    private fun plan(now: Instant) =
        ReminderPlan(tasks.asLeft(), minOf(settings.remindersChecked, now), settings.morning, tasks.zone)

    private fun setAlarm(at: Instant) {
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()
        if (exact) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), alarm())
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), alarm())
        }
    }

    private fun alarm() = broadcast(Intent(context, ReminderReceiver::class.java).setAction(ACTION_CHECK))

    private fun show(ready: List<Reminder>, overview: Overview) {
        val many = ready.size > 1
        for (reminder in ready) {
            val task = tasks.find(reminder.task.id, overview.now) ?: continue
            notifications.notify("${task.id}", TASK_NOTIFICATION, notification(task, overview, quiet = many))
        }
        // Android takes a moment to list the new ones, so count them too.
        val count = (shown().keys + ready.map { "${it.task.id}" }).size
        if (count > 1) notifications.notify(SUMMARY_NOTIFICATION, summary(count, quiet = !many))
    }

    private fun notification(task: Task, overview: Overview, quiet: Boolean): Notification {
        val view = overview.view(task)
        val builder = Notification.Builder(context, if (view.dueTime != null) TIMED else DAILY)
            .setSmallIcon(R.drawable.notification)
            .setColor(context.getColor(R.color.launcher_background))
            .setContentTitle(task.title)
            .setContentText(describeReminder(view))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(open(task.id))
            .setAutoCancel(true)
            .setGroup(GROUP)
            .addExtras(Bundle().apply { putLong(EXTRA_VERSION, task.updatedAt.toEpochMilli()) })
            .addAction(action("Mark done", ACTION_DONE, task))
        // Several at once make one sound between them.
        if (quiet) builder.setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
        if (view.movable && view.dueDay != null) builder.addAction(action("Tomorrow", ACTION_TOMORROW, task))
        return builder.build()
    }

    private fun summary(count: Int, quiet: Boolean) = Notification.Builder(context, DAILY)
        .setSmallIcon(R.drawable.notification)
        .setColor(context.getColor(R.color.launcher_background))
        .setContentTitle("$count tasks")
        .setContentIntent(open(null))
        .setAutoCancel(true)
        .setGroup(GROUP)
        .setGroupSummary(true)
        .setGroupAlertBehavior(if (quiet) Notification.GROUP_ALERT_CHILDREN else Notification.GROUP_ALERT_ALL)
        .build()

    private fun action(name: String, action: String, task: Task): Notification.Action {
        val intent = Intent(context, ReminderReceiver::class.java)
            .setAction(action)
            .setData(address(task.id))
            .putExtra(EXTRA_TASK, "${task.id}")
            .putExtra(EXTRA_DUE, task.due?.at?.toEpochMilli() ?: 0)
        return Notification.Action.Builder(null, name, broadcast(intent)).build()
    }

    private fun open(id: UUID?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (id != null) intent.setData(address(id)).putExtra(EXTRA_TASK, "$id")
        return PendingIntent.getActivity(context, 0, intent, FLAGS)
    }

    private fun broadcast(intent: Intent) = PendingIntent.getBroadcast(context, 0, intent, FLAGS)

    /** Android tells pending intents apart by their address, not their extras. */
    private fun address(id: UUID) = Uri.parse("todo:$id")

    /** A task that has been changed since its notification was shown has been dealt with. */
    private fun clearOld() {
        val current = tasks.asLeft().associateBy { "${it.id}" }
        val shown = shown()
        val old = shown.filter { (tag, version) -> current[tag]?.updatedAt != version }
        for (tag in old.keys) notifications.cancel(tag, TASK_NOTIFICATION)
        if (shown.size == old.size) notifications.cancel(SUMMARY_NOTIFICATION)
    }

    /** The tasks that have a notification now, and when they were last changed before it. */
    private fun shown(): Map<String, Instant> = notifications.activeNotifications
        .filter { it.id == TASK_NOTIFICATION && it.tag != null }
        .associate { it.tag to Instant.ofEpochMilli(it.notification.extras.getLong(EXTRA_VERSION)) }

    private companion object {
        const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    }
}
