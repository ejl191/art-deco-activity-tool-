package com.ejl191.outings

import android.content.Context
import androidx.work.*
import com.ejl191.outings.core.*
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** Notes where the phone is about every 15 minutes, and turns longer stays into visits. Runs only while tracking is on. Sends nothing anywhere. */
class TrackWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as OutingsApp
        if (!app.journal.settings.value.tracking || !app.locator.always()) return Result.success()
        val here = app.locator.fix() ?: return Result.success()
        note(app.journal, Fix(Point(here.latitude, here.longitude), Instant.ofEpochMilli(here.time), here.accuracy.toDouble()))
        return Result.success()
    }

    companion object {
        /** Adds a fix, saves any stay that has ended, and clears fixes that are no longer needed. */
        internal fun note(journal: Journal, fix: Fix, zone: ZoneId = ZoneId.systemDefault()) {
            journal.putFix(fix)
            val fixes = journal.fixes()
            // Wherever the phone spends the small hours is home, which is never kept as a visit.
            Timeline.home(fixes.filter { it.time.atZone(zone).hour in 1..4 }.map { it.at })?.let { journal.putHome(it) }
            val home = journal.home()
            val stays = Stays.find(fixes)
            val out = stays.filter { home == null || home.to(it.at) > Timeline.NEAR_HOME }
            if (out.isNotEmpty()) journal.putBeen(Timeline.gather(out, listOfNotNull(home)), tracked = true)
            // A stay that has been saved must not be counted again, and nothing is kept past two days.
            stays.maxOfOrNull { it.end.epochSecond }?.let { journal.removeFixes(it + 1) }
            journal.removeFixes(fix.time.epochSecond - 48 * 3600)
        }

        /** Starts or stops to match the setting. */
        fun sync(context: Context, on: Boolean) {
            val work = WorkManager.getInstance(context)
            if (!on) work.cancelUniqueWork("track")
            // Fifteen minutes is the shortest interval Android allows.
            else work.enqueueUniquePeriodicWork("track", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<TrackWorker>(15, TimeUnit.MINUTES).setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build())
        }
    }
}
