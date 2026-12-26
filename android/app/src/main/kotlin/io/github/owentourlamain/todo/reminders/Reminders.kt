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
import io.github.owentourlamain.todo.core.ReminderPlan
import io.github.owentourlamain.todo.core.Task
import io.github.owentourlamain.todo.core.Tasks
import io.github.owentourlamain.todo.core.describeReminder
import io.github.owentourlamain.todo.storage.Settings
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale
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
private const val MOST = 20 // Android shows an app's first 50 notifications, and fewer of a group

/**
 * Notifications about tasks, with Android's own alarms and notifications.
 *
 * One alarm is set at a time, for whatever comes next. When it goes off, or whenever else this is
 * asked to look, everything that has come up since the last look is shown.
 */
class Reminders(private val context: Context, private val tasks: Tasks, private val settings: Settings) {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)

    init {
        // Two channels, so that Android's settings can treat them differently.
        notifications.createNotificationChannels(
            listOf(
                NotificationChannel(TIMED, "When a task's time comes", NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(DAILY, "A list each morning", NotificationManager.IMPORTANCE_DEFAULT),
            ),
        )
    }

    /** Has the person let this app notify them? */
    fun allowed() = notifications.areNotificationsEnabled()

    /** Notify about what has come up, and set the alarm for what comes next. */
    fun check() {
        val now = Instant.now().truncatedTo(ChronoUnit.MILLIS)
        val plan = plan(now)
        val nudges = plan.nudges(now).map { it.id }
        val overview = Overview(tasks, now)
        val today = if (plan.daily(now)) overview.list.today.take(MOST).map { it.task.id } else emptyList()
        settings.remindersChecked = now
        clearOld()
        if (allowed()) {
            show(today, overview, listed = true)
            show(nudges - today.toSet(), overview, listed = false)
        }
        setNextAlarm()
    }

    /** After a change to a task: take away what is no longer news, and set the alarm again. */
    fun update() {
        clearOld()
        setNextAlarm()
    }

    private fun setNextAlarm() {
        val next = plan(Instant.now()).next()
        if (next == null) alarms.cancel(alarm()) else setAlarm(next)
    }

    /** After a change to the settings: only remind of what comes up from now on. */
    fun restart() {
        settings.remindersChecked = Instant.now()
        update()
    }

    /** If the clock was put back, the last look can seem to be in the future. */
    private fun plan(now: Instant) = ReminderPlan(
        tasks.asLeft(), minOf(settings.remindersChecked, now), settings.morning, tasks.zone,
        nudges = settings.notify, daily = settings.daily,
    )

    private fun setAlarm(at: Instant) {
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()
        if (exact) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), alarm())
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), alarm())
        }
    }

    private fun alarm() = broadcast(Intent(context, ReminderReceiver::class.java).setAction(ACTION_CHECK))

    /**
     * Each task has its own notification, and Android shows them as one that opens out.
     *
     * Today's list makes one sound for all of it, and a nudge makes its own.
     */
    private fun show(ids: List<UUID>, overview: Overview, listed: Boolean) {
        if (ids.isEmpty()) return
        val quiet = listed && ids.size > 1
        ids.forEachIndexed { place, id ->
            val task = tasks.find(id, overview.now) ?: return@forEachIndexed
            notifications.notify("$id", TASK_NOTIFICATION, notification(task, overview, listed, place, quiet))
        }
        // Android takes a moment to list the new ones, so count them too.
        summarize((shown().keys + ids.map { "$it" }).size, quiet = !quiet)
    }

    /** The line above the group. One task on its own needs none. */
    private fun summarize(count: Int, quiet: Boolean) {
        if (count > 1) notifications.notify(SUMMARY_NOTIFICATION, summary(count, quiet)) else notifications.cancel(SUMMARY_NOTIFICATION)
    }

    private fun notification(task: Task, overview: Overview, listed: Boolean, place: Int, quiet: Boolean): Notification {
        val view = overview.view(task)
        val builder = Notification.Builder(context, if (listed) DAILY else TIMED)
            .setSmallIcon(R.drawable.notification)
            .setColor(context.getColor(R.color.launcher_background))
            .setContentTitle(task.title)
            .setContentText(describeReminder(view))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(open(task.id))
            .setAutoCancel(true)
            .setGroup(GROUP)
            .setSortKey("%03d".format(Locale.ROOT, place)) // the same order as in the app
            .addExtras(Bundle().apply { putLong(EXTRA_VERSION, task.updatedAt.toEpochMilli()) })
            .addAction(action("Mark done", ACTION_DONE, task))
        // Several at once make one sound between them.
        if (quiet) builder.setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
        // Moving a task that is done several times a day would drop the rest of today.
        if (view.movable && view.dueDay != null && view.progress == null) builder.addAction(action("Tomorrow", ACTION_TOMORROW, task))
        return builder.build()
    }

    private fun summary(count: Int, quiet: Boolean) = Notification.Builder(context, DAILY)
        .setSmallIcon(R.drawable.notification)
        .setColor(context.getColor(R.color.launcher_background))
        .setContentTitle("$count to do")
        .setStyle(Notification.InboxStyle().setSummaryText("$count to do"))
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
        if (old.isNotEmpty()) summarize(shown.size - old.size, quiet = true)
    }

    /** The tasks that have a notification now, and when they were last changed before it. */
    private fun shown(): Map<String, Instant> = notifications.activeNotifications
        .filter { it.id == TASK_NOTIFICATION && it.tag != null }
        .associate { it.tag to Instant.ofEpochMilli(it.notification.extras.getLong(EXTRA_VERSION)) }

    private companion object {
        const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    }
}
