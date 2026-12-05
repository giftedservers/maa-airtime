package ke.co.maainvest.airtimesmsagent

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

class ReceiptSyncJobService : JobService() {
    @Volatile private var running = false
    private var worker: Thread? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (running) return true
        running = true
        worker = Thread {
            val retry = try { ApiClient.flushPending(applicationContext) } catch (_: Exception) { true }
            running = false
            jobFinished(params, retry)
        }.apply { name = "maa-airtime-receipt-sync"; start() }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        worker?.interrupt()
        running = false
        return true
    }

    companion object {
        private const val JOB_ID = 48126

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            val component = ComponentName(context, ReceiptSyncJobService::class.java)
            val builder = JobInfo.Builder(JOB_ID, component)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(true)
            scheduler.schedule(builder.build())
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
