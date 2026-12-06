package ke.co.maainvest.airtimesmsagent

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper

/** Background retry worker. The manual Sync button uses an immediate worker instead. */
class ReceiptSyncJobService : JobService() {
    @Volatile private var worker: Thread? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (worker?.isAlive == true) return true
        val thread = Thread({
            val retry = try {
                ApiClient.flushPending(applicationContext)
            } catch (e: Exception) {
                SecureStore.putPlain(
                    applicationContext,
                    "last_sync",
                    "Background sync failed; reports remain encrypted on this phone for retry."
                )
                true
            }
            Handler(Looper.getMainLooper()).post {
                worker = null
                jobFinished(params, retry)
            }
        }, "maa-airtime-receipt-sync")
        worker = thread
        thread.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        worker?.interrupt()
        worker = null
        return true
    }

    companion object {
        private const val JOB_ID = 48126

        /** Never let JobScheduler/device-policy issues crash the UI or SMS listener. */
        fun schedule(context: Context) {
            try {
                val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
                    ?: return
                val component = ComponentName(context, ReceiptSyncJobService::class.java)
                // BootCompletedReceiver re-queues work after restart; no persisted job is needed.
                val builder = JobInfo.Builder(JOB_ID, component)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                val result = scheduler.schedule(builder.build())
                if (result != JobScheduler.RESULT_SUCCESS) {
                    SecureStore.putPlain(context, "last_sync", "Background retry could not be scheduled; use Sync pending reports now")
                }
            } catch (e: Exception) {
                runCatching {
                    SecureStore.putPlain(
                        context,
                        "last_sync",
                        "Background retry is temporarily unavailable. Use manual sync when the app is open."
                    )
                }
            }
        }
    }
}

class BootCompletedReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: android.content.Intent) {
        if (intent.action == android.content.Intent.ACTION_BOOT_COMPLETED && ReceiptQueue.count(context) > 0) {
            ReceiptSyncJobService.schedule(context)
        }
    }
}
