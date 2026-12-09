package jp.mu.nutritionbridge

import android.content.Context
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Background SAF import, every 15 minutes (SPEC section 8, as corrected
 * by the 設計原則の訂正: after setup the user never has to open the app,
 * so this worker is the only import trigger that matters — 15 minutes is
 * WorkManager's minimum periodic interval).
 *
 * Silent on success. A notification is posted only for a problem the
 * user can act on — files that failed validation, files that could not
 * be moved to processed/, a missing folder pick, or a missing Health
 * Connect permission — and the same problem is re-notified at most once
 * a day.
 *
 * v0.5: the transport is the SAF-picked folder only (it may live in
 * Google Drive through its DocumentsProvider, or in local storage). No
 * sign-in, no OAuth, no network constraint: a local folder must import
 * offline too, and a Drive-backed folder that is unreachable simply
 * fails this pass — the next periodic pass 15 minutes later is the
 * retry, so transient provider/network trouble never needs WorkManager
 * backoff here.
 */
class ImportWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        val store = ImportStore(context)
        val writer = HealthConnectWriter(context)

        if (!writer.isAvailable || !writer.hasWritePermission()) {
            notifyProblemThrottled(context, store, PROBLEM_PERMISSION,
                context.getString(R.string.notif_permission_required))
            return Result.success()
        }
        val folderUriString = store.folderUri
        if (folderUriString == null) {
            notifyProblemThrottled(context, store, PROBLEM_FOLDER,
                context.getString(R.string.notif_folder_required))
            return Result.success()
        }

        val result =
            try {
                SafImporter(context, store, writer).sync(Uri.parse(folderUriString))
            } catch (e: SecurityException) {
                // The persisted URI permission was revoked, or the
                // provider no longer honours it: the user must pick
                // the folder again.
                notifyProblemThrottled(context, store, PROBLEM_FOLDER,
                    context.getString(R.string.notif_folder_required))
                return Result.success()
            } catch (e: Exception) {
                notifyProblemThrottled(context, store, PROBLEM_FAILED,
                    context.getString(R.string.notif_failed, e.message ?: e.javaClass.simpleName))
                return Result.success()
            }

        store.lastResult = buildSummary(context, result)
        if (result.hasAnomaly) {
            val lines = mutableListOf<String>()
            if (result.rejected.isNotEmpty()) {
                lines.add(
                    context.getString(
                        R.string.result_rejected,
                        result.rejected.size,
                        result.rejected.joinToString("; "),
                    )
                )
            }
            if (result.moveFailures.isNotEmpty()) {
                lines.add(
                    context.getString(
                        R.string.notif_move_failed,
                        result.moveFailures.joinToString("; "),
                    )
                )
            }
            notifyProblemThrottled(
                context,
                store,
                PROBLEM_FILES + result.rejected.hashCode() + result.moveFailures.hashCode(),
                lines.joinToString("\n"),
            )
        }
        return Result.success()
    }

    private fun notifyProblemThrottled(context: Context, store: ImportStore, key: String, body: String) {
        val now = System.currentTimeMillis()
        if (store.lastProblemKey == key && now - store.lastProblemNotifiedAtMillis < RENOTIFY_INTERVAL_MS) {
            return
        }
        store.lastProblemKey = key
        store.lastProblemNotifiedAtMillis = now
        Notifier.notifyProblem(context, body)
    }

    companion object {
        private const val PROBLEM_PERMISSION = "permission"
        private const val PROBLEM_FOLDER = "folder"
        private const val PROBLEM_FAILED = "failed"
        private const val PROBLEM_FILES = "files:"
        private const val RENOTIFY_INTERVAL_MS = 24 * 60 * 60 * 1000L

        private const val WORK_NAME = "saf_import_periodic"
        private const val INTERVAL_MINUTES = 15L

        /**
         * Enqueues the periodic background import. UPDATE (not KEEP) so
         * an install that already scheduled an older cadence or work
         * name gets it replaced on the next app start. The old
         * Drive-named work ("drive_import_periodic") is cancelled
         * explicitly: v0.5 has no Drive path for it to run.
         */
        fun schedule(context: Context) {
            val workManager = WorkManager.getInstance(context)
            workManager.cancelUniqueWork(LEGACY_WORK_NAME)
            val request =
                PeriodicWorkRequestBuilder<ImportWorker>(INTERVAL_MINUTES, TimeUnit.MINUTES)
                    .build()
            workManager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        private const val LEGACY_WORK_NAME = "drive_import_periodic"

        /** Same summary wording as the in-app last-result line. */
        fun buildSummary(context: Context, result: SafSyncResult): String {
            val lines = mutableListOf<String>()
            lines.add(context.getString(R.string.result_imported, result.importedCount))
            if (result.skippedAlreadyProcessed > 0) {
                lines.add(context.getString(R.string.result_skipped, result.skippedAlreadyProcessed))
            }
            if (result.rejected.isNotEmpty()) {
                lines.add(
                    context.getString(
                        R.string.result_rejected,
                        result.rejected.size,
                        result.rejected.joinToString("; "),
                    )
                )
            }
            if (result.moveFailures.isNotEmpty()) {
                lines.add(
                    context.getString(
                        R.string.notif_move_failed,
                        result.moveFailures.joinToString("; "),
                    )
                )
            }
            return lines.joinToString("\n")
        }
    }
}
