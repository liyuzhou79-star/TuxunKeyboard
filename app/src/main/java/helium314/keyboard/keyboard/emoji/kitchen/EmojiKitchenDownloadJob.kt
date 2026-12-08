// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji.kitchen

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * "Download everything" for Emoji Kitchen: fetches all latest combinations on an unmetered network.
 * Already downloaded files are skipped, so the job simply resumes whenever the system restarts it.
 */
class EmojiKitchenDownloadJob : JobService() {
    private val stopped = AtomicBoolean(false)
    private var worker: Thread? = null

    override fun onStartJob(params: JobParameters): Boolean {
        stopped.set(false)
        worker = Thread({
            val finished = runDownload(applicationContext, stopped)
            jobFinished(params, !finished && !stopped.get())
        }, "emoji-kitchen-job").also { it.start() }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped.set(true)
        return true // reschedule, the next run continues where this one stopped
    }

    companion object {
        private const val JOB_ID = 0x4b17c4e1

        private fun scheduler(context: Context) = ContextCompat.getSystemService(context, JobScheduler::class.java)!!

        fun schedule(context: Context) {
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, EmojiKitchenDownloadJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setPersisted(true)
                .setBackoffCriteria(TimeUnit.MINUTES.toMillis(5), JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build()
            scheduler(context).schedule(job)
        }

        fun cancel(context: Context) = scheduler(context).cancel(JOB_ID)

        fun isScheduled(context: Context) =
            scheduler(context).allPendingJobs.any { it.id == JOB_ID }

        /** Downloaded and total combinations while the job runs, null otherwise. */
        val progress: StateFlow<Pair<Int, Int>?> get() = _progress
        private val _progress = MutableStateFlow<Pair<Int, Int>?>(null)

        /** Returns true when every latest combination is available (or permanently missing upstream). */
        private fun runDownload(context: Context, stopped: AtomicBoolean): Boolean {
            val index = EmojiKitchenStore.index(context)
            val combos = LinkedHashSet<KitchenCombo>()
            for (e in 0 until index.emojiCount) combos.addAll(index.combosFor(e, includeOlder = false))
            val completed = AtomicInteger(0)
            _progress.value = 0 to combos.size
            val pool = Executors.newFixedThreadPool(6)
            val failed = AtomicBoolean(false)
            try {
                for (c in combos) {
                    if (stopped.get()) break
                    if (EmojiKitchenStore.isDownloaded(context, c)) {
                        _progress.value = completed.incrementAndGet() to combos.size
                        continue
                    }
                    pool.execute {
                        if (stopped.get()) return@execute
                        if (EmojiKitchenStore.downloadBlocking(context, c) || EmojiKitchenStore.isMissing(context, c))
                            _progress.value = completed.incrementAndGet() to combos.size
                        else failed.set(true)
                    }
                }
                pool.shutdown()
                pool.awaitTermination(1, TimeUnit.DAYS)
            } finally {
                _progress.value = null
            }
            return !stopped.get() && !failed.get()
        }
    }
}
