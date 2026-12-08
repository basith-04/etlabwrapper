package edu.vjec.campusday

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class CampusWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == BOUNDARY) {
            updateAsync(context)
        } else super.onReceive(context, intent)
    }
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        CampusJobs.ensure(context)
        updateAsync(context)
    }
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        updateAsync(context)
    override fun onDisabled(context: Context) {
        context.getSystemService(AlarmManager::class.java).cancel(boundaryIntent(context))
    }

    private fun updateAsync(context: Context) {
        val pending = goAsync()
        val repo = (context.applicationContext as CampusApp).repository
        repo.scope.launch {
            try { renderAll(context, repo.snapshot()) } finally { pending.finish() }
        }
    }

    companion object {
        private const val BOUNDARY = "edu.vjec.campusday.CLASS_BOUNDARY"
        private fun boundaryIntent(context: Context) = PendingIntent.getBroadcast(context, 80,
            Intent(context, CampusWidget::class.java).setAction(BOUNDARY), PendingIntent.FLAG_IMMUTABLE)

        fun renderAll(context: Context, snapshot: Snapshot = (context.applicationContext as CampusApp).repository.state.value.snapshot) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, CampusWidget::class.java))
            if (ids.isEmpty()) return
            val now = campusNow()
            val next = snapshot.timetable?.value?.next(now, snapshot.term)
            val attendance = snapshot.attendance
            for (id in ids) {
                val widget = RemoteViews(context.packageName, R.layout.campus_widget)
                fun label(view: Int, text: String?) {
                    widget.setTextViewText(view, text.orEmpty())
                    widget.setViewVisibility(view, if (text == null) View.GONE else View.VISIBLE)
                }
                label(R.id.widget_next, next?.lesson?.subject?.name ?: when {
                    snapshot.session == Session.NEW -> "Sign in to ETLab"
                    snapshot.timetable == null -> "Timetable unavailable"
                    else -> "No upcoming class"
                })
                label(R.id.widget_time, next?.let { (date, lesson) ->
                    listOfNotNull("Next", bells[lesson.period]?.start?.display(), "P${lesson.period}",
                        date.takeIf { it != now.toLocalDate() }?.format(shortDate)).joinToString(" · ")
                } ?: "Next class")
                label(R.id.widget_overall, attendance?.value?.overall?.display() ?: "—")
                label(R.id.widget_attendance_status, when (snapshot.session) {
                    Session.EXPIRED -> "Sign in to refresh"
                    Session.ACTIVE -> if (attendance == null) "Awaiting sync" else null
                    Session.NEW -> null
                })
                widget.setOnClickPendingIntent(R.id.widget_schedule, destination(context, "Today", 81))
                widget.setOnClickPendingIntent(R.id.widget_attendance, destination(context, "Attendance", 82))
                manager.updateAppWidget(id, widget)
            }
            val midnight = now.toLocalDate().plusDays(1).atStartOfDay(campusZone)
            val bell = next?.let { entry -> bells[entry.lesson.period]?.start?.let { entry.date.atTime(it).atZone(campusZone) } }
            val recheck = if (bell != null) minOf(bell, midnight) else midnight
            context.getSystemService(AlarmManager::class.java).set(AlarmManager.RTC,
                recheck.toInstant().toEpochMilli(), boundaryIntent(context))
        }

        private fun destination(context: Context, value: String, code: Int) = PendingIntent.getActivity(context, code,
            Intent(context, MainActivity::class.java).putExtra("destination", value)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}

object CampusJobs {
    fun ensure(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(704) == null) scheduler.schedule(
            JobInfo.Builder(704, ComponentName(context, CampusSyncJob::class.java))
                .setPeriodic(60 * 60 * 1000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setRequiresBatteryNotLow(true)
                .build()
        )
    }
}

class CampusSyncJob : JobService() {
    private var running: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        val repo = (application as CampusApp).repository
        running = repo.scope.launch {
            try { repo.refresh(); CampusWidget.renderAll(this@CampusSyncJob) }
            finally { launch(kotlinx.coroutines.Dispatchers.Main) { jobFinished(params, false) } }
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return true
    }
}
