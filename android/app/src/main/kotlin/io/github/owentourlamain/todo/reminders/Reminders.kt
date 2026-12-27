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
import io.github.owentourlamain.todo.core.ListTimes
import io.github.owentourlamain.todo.core.Nudge
import io.github.owentourlamain.todo.core.NudgeKind
import io.github.owentourlamain.todo.core.Overview
import io.github.owentourlamain.todo.core.ReminderPlan
import io.github.owentourlamain.todo.core.Task
import io.github.owentourlamain.todo.core.TaskView
import io.github.owentourlamain.todo.core.Tasks
import io.github.owentourlamain.todo.core.dayIn
import io.github.owentourlamain.todo.core.describeReminder
import io.github.owentourlamain.todo.core.reminderOrder
import io.github.owentourlamain.todo.storage.Settings
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

const val EXTRA_TASK = "task"
const val EXTRA_DUE = "due"
const val ACTION_CHECK = "io.github.owentourlamain.todo.CHECK"
const val ACTION_DONE = "io.github.owentourlamain.todo.DONE"
const val ACTION_TOMORROW = "io.github.owentourlamain.todo.TOMORROW"

const val ACTION_SWIPED = "io.github.owentourlamain.todo.SWIPED"

private const val EXTRA_VERSION = "io.github.owentourlamain.todo.VERSION"
private const val EXTRA_WORDS = "io.github.owentourlamain.todo.WORDS"
private const val MOST = 20 // Android shows an app's first 50 notifications, and fewer of a group
private val TOGETHER: Duration = Duration.ofMinutes(5)

/**
 * The two kinds of notification. Each task has its own, with the task's id as its tag, and Android
 * shows those of a kind as one that opens out.
 *
 * Each kind has its own channel, so that Android's settings can treat them differently.
 */
private enum class Kind(val channel: String, val task: Int, val summary: Int) {
    NUDGE("timed", 1, 2),
    LIST("daily", 3, 4),
}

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
        notifications.createNotificationChannels(
            listOf(
                NotificationChannel(Kind.NUDGE.channel, "When a task's time comes", NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(Kind.LIST.channel, "Today's list", NotificationManager.IMPORTANCE_DEFAULT),
            ),
        )
    }

    /** Has the person let this app notify them? */
    fun allowed() = notifications.areNotificationsEnabled()

    /** Notify about what has come up, and set the alarm for what comes next. */
    fun check() {
        val now = now()
        val plan = plan(now)
        val overview = Overview(tasks, now)
        val nudges = plan.nudges(now)
        settings.remindersChecked = now
        clearOldNudges()
        val rang = allowed() && nudge(nudges, overview)
        showList(overview, ring = plan.morningCame(now) && !rang)
        setNextAlarm(now)
    }

    /** After a change to a task: take away what is no longer news, and set the alarm again. */
    fun update() {
        val now = now()
        clearOldNudges()
        showList(Overview(tasks, now), ring = false)
        setNextAlarm(now)
    }

    /** After a change to the settings: only remind of what comes up from now on. */
    fun restart() {
        settings.remindersChecked = now()
        update()
    }

    /** Today's list was swiped away, or part of it. It comes back after a few minutes. */
    fun swiped() {
        settings.listSwiped = now()
    }

    /** Show today's list now. False if there is nothing on it. */
    fun showListNow(): Boolean {
        settings.listAsked = now()
        update()
        return Overview(tasks, now()).list.today.isNotEmpty()
    }

    private fun now() = Instant.now().truncatedTo(ChronoUnit.MILLIS)

    private fun setNextAlarm(now: Instant) {
        val next = plan(now).next(now)
        if (next == null) alarms.cancel(alarm()) else setAlarm(next)
    }

    /** If the clock was put back, the last look can seem to be in the future. */
    private fun plan(now: Instant) = ReminderPlan(
        tasks.asLeft(), minOf(settings.remindersChecked, now), settings.morning, tasks.zone,
        nudging = settings.notify, list = listTimes(),
    )

    private fun listTimes() =
        if (settings.daily) ListTimes(settings.morning, settings.listSwiped, settings.listAsked) else null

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
     * Show nudges, and say whether they made a sound.
     *
     * A nudge takes the place of the last one for the same task. If that is still there, being
     * reminded again only changes its words, unless the task is important. Several that come within
     * a few minutes make one sound between them, apart from important ones.
     */
    private fun nudge(nudges: List<Pair<Task, Nudge>>, overview: Overview): Boolean {
        if (nudges.isEmpty()) return false
        val shown = shown(Kind.NUDGE).keys
        val justRang = settings.lastRang?.let { it <= overview.now && it > overview.now - TOGETHER } == true
        val views = nudges.map { (task, nudge) -> overview.view(tasks.find(task.id, overview.now) ?: task) to nudge.kind }
        val loud = views.filter { (view, kind) ->
            view.task.important || (!justRang && (kind != NudgeKind.AGAIN || "${view.task.id}" !in shown))
        }.map { (view, _) -> view.task.id }
        for ((view, kind) in views) {
            post(Kind.NUDGE, view, describeReminder(view, kind), ring = loud.singleOrNull() == view.task.id)
        }
        summarize(Kind.NUDGE, shown + views.map { (view, _) -> "${view.task.id}" }, ring = loud.size > 1)
        if (loud.isNotEmpty()) settings.lastRang = overview.now
        return loud.isNotEmpty()
    }

    /** Make the notifications for today's list match it, if it is its time to show. */
    private fun showList(overview: Overview, ring: Boolean) {
        val shown = shown(Kind.LIST)
        val list = listTimes()
        val today = if (list == null || !allowed()) emptyList() else overview.list.today.take(MOST)
        val showing = list != null && list.showing(overview.now, tasks.zone)
        // What was swiped away stays away for a while, but what is left is still kept up to date.
        val swipedToday = list?.swiped?.let { it.dayIn(tasks.zone) == overview.today } == true
        val wanted = today.filter { showing || (swipedToday && "${it.task.id}" in shown) }.associateBy { "${it.task.id}" }
        for (tag in shown.keys - wanted.keys) notifications.cancel(tag, Kind.LIST.task)
        for ((tag, view) in wanted) {
            val words = describeReminder(view)
            val alone = ring && wanted.size == 1
            // Android drops changes that come too fast, so leave alone what is already right.
            if (alone || shown[tag] != Shown(view.task.updatedAt, words)) post(Kind.LIST, view, words, ring = alone)
        }
        summarize(Kind.LIST, wanted.keys, ring = ring && wanted.size > 1)
    }

    /**
     * The line above the group. One task on its own needs none, but Android takes away the tasks
     * with their summary, so one that is there stays until the last task goes.
     */
    private fun summarize(kind: Kind, tags: Set<String>, ring: Boolean) {
        if (tags.isEmpty()) return notifications.cancel(kind.summary)
        val words = if (kind == Kind.LIST) "${tags.size} to do today" else "${tags.size} to do now"
        val shown = notifications.activeNotifications.firstOrNull { it.id == kind.summary }
        if (tags.size == 1 && shown == null) return
        if (!ring && shown?.notification?.extras?.getString(EXTRA_WORDS) == words) return
        val builder = builder(kind, ring)
            .setContentTitle(words)
            .setStyle(Notification.InboxStyle().setSummaryText(words))
            .setContentIntent(open(null))
            .setGroupSummary(true)
            .addExtras(Bundle().apply { putString(EXTRA_WORDS, words) })
        if (kind == Kind.LIST) builder.setDeleteIntent(swipedAway())
        // Only the summary can ring for a group, and only the task for one on its own.
        builder.setGroupAlertBehavior(if (ring) Notification.GROUP_ALERT_SUMMARY else Notification.GROUP_ALERT_CHILDREN)
        notifications.notify(kind.summary, builder.build())
    }

    private fun post(kind: Kind, view: TaskView, words: String, ring: Boolean) {
        val task = view.task
        val builder = builder(kind, ring)
            .setContentTitle(task.title)
            .setContentText(words)
            .setContentIntent(open(task.id))
            .setSortKey(reminderOrder(view)) // the same order as in the app
            .addExtras(Bundle().apply { putLong(EXTRA_VERSION, task.updatedAt.toEpochMilli()); putString(EXTRA_WORDS, words) })
            .addAction(action("Mark done", ACTION_DONE, task))
            .setGroupAlertBehavior(if (ring) Notification.GROUP_ALERT_CHILDREN else Notification.GROUP_ALERT_SUMMARY)
        if (kind == Kind.LIST) builder.setDeleteIntent(swipedAway())
        // Moving a task that is done several times a day would drop the rest of today.
        if (view.movable && view.dueDay != null && view.progress == null) builder.addAction(action("Tomorrow", ACTION_TOMORROW, task))
        notifications.notify("${task.id}", kind.task, builder.build())
    }

    private fun builder(kind: Kind, ring: Boolean) = Notification.Builder(context, kind.channel)
        .setSmallIcon(R.drawable.notification)
        .setColor(context.getColor(R.color.launcher_background))
        .setCategory(Notification.CATEGORY_REMINDER)
        .setGroup(kind.channel)
        .setAutoCancel(kind == Kind.NUDGE)
        .setOngoing(kind == Kind.LIST) // "Clear all" leaves these
        .setOnlyAlertOnce(!ring)

    private fun action(name: String, action: String, task: Task): Notification.Action {
        val intent = Intent(context, ReminderReceiver::class.java)
            .setAction(action)
            .setData(address(task.id))
            .putExtra(EXTRA_TASK, "${task.id}")
            .putExtra(EXTRA_DUE, task.due?.at?.toEpochMilli() ?: 0)
        return Notification.Action.Builder(null, name, broadcast(intent)).build()
    }

    private fun swipedAway() = broadcast(Intent(context, ReminderReceiver::class.java).setAction(ACTION_SWIPED))

    private fun open(id: UUID?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (id != null) intent.setData(address(id)).putExtra(EXTRA_TASK, "$id")
        return PendingIntent.getActivity(context, 0, intent, FLAGS)
    }

    private fun broadcast(intent: Intent) = PendingIntent.getBroadcast(context, 0, intent, FLAGS)

    /** Android tells pending intents apart by their address, not their extras. */
    private fun address(id: UUID) = Uri.parse("todo:$id")

    /** A task that has been changed since its nudge was shown has been dealt with. */
    private fun clearOldNudges() {
        val current = tasks.asLeft().associateBy { "${it.id}" }
        val shown = shown(Kind.NUDGE)
        val old = shown.filter { (tag, was) -> current[tag]?.updatedAt != was.version }.keys
        for (tag in old) notifications.cancel(tag, Kind.NUDGE.task)
        if (old.isNotEmpty()) summarize(Kind.NUDGE, shown.keys - old, ring = false)
    }

    /** What a notification says about its task, and when the task had last been changed. */
    private data class Shown(val version: Instant, val words: String?)

    private fun shown(kind: Kind): Map<String, Shown> = notifications.activeNotifications
        .filter { it.id == kind.task && it.tag != null }
        .associate {
            val extras = it.notification.extras
            it.tag to Shown(Instant.ofEpochMilli(extras.getLong(EXTRA_VERSION)), extras.getString(EXTRA_WORDS))
        }

    private companion object {
        const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    }
}
