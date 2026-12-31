package com.pdrive.android.transfer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pdrive.android.R
import com.pdrive.shared.session.DriveSessionController
import com.pdrive.shared.transfer.TransferOutcome
import kotlinx.coroutines.CancellationException
import java.util.concurrent.atomic.AtomicReference

/**
 * Process-scoped bridge so [TransferWorker] can drain the active unlocked session's
 * upload queue without persisting raw VaultMasterKey bytes to disk.
 */
object TransferRuntimeRegistry {
    private val activeController = AtomicReference<DriveSessionController?>(null)

    fun attach(controller: DriveSessionController) {
        activeController.set(controller)
    }

    fun detach(controller: DriveSessionController) {
        activeController.compareAndSet(controller, null)
    }

    fun current(): DriveSessionController? = activeController.get()
}

/**
 * WorkManager background transfer worker compliant with Android 14/15 restrictions.
 * Uses expedited / user-initiated work with a notification channel rather than a
 * long-running dataSync foreground service (Blueprint Section 2 & Phase 4).
 */
class TransferWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val UNIQUE_WORK_NAME = "pdrive_transfer_queue"
        private const val NOTIFICATION_CHANNEL_ID = "pdrive_transfers"
        private const val NOTIFICATION_ID = 4102

        fun enqueueDrain(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = OneTimeWorkRequestBuilder<TransferWorker>()
                .setConstraints(constraints)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )
        }

        fun cancelActiveDrain(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        ensureNotificationChannel()
        val notification = NotificationCompat.Builder(applicationContext, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(applicationContext.getString(R.string.transfer_notification_title))
            .setContentText(applicationContext.getString(R.string.transfer_notification_body))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    override suspend fun doWork(): Result {
        val controller = TransferRuntimeRegistry.current() ?: return Result.success()
        if (controller.state.value.isLocked) {
            return Result.success()
        }

        try {
            while (!isStopped) {
                val outcome = controller.processNextUpload() ?: break
                when (outcome) {
                    is TransferOutcome.Completed -> {
                        cleanupStagedSourceFile(controller, outcome.transferId)
                        continue
                    }
                    is TransferOutcome.WaitingFlood -> return Result.retry()
                    is TransferOutcome.Failed -> return Result.retry()
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        }
        return Result.success()
    }

    /**
     * Deletes temporary staged copies inside upload_staging / camera_backup_staging after
     * verified upload completion so app storage does not fill up. Never touches files outside app staging dirs.
     */
    private fun cleanupStagedSourceFile(controller: com.pdrive.shared.session.DriveSessionController, transferId: String) {
        val transfer = controller.getTransfer(transferId) ?: return
        val source = java.io.File(transfer.source)
        val allowedRoots = listOf(
            java.io.File(applicationContext.filesDir, "upload_staging").canonicalFile,
            java.io.File(applicationContext.filesDir, "camera_backup_staging").canonicalFile
        )
        runCatching {
            val canonical = source.canonicalFile
            if (allowedRoots.any { root -> canonical.path.startsWith(root.path + java.io.File.separator) }) {
                if (canonical.exists()) canonical.delete()
            }
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val existing = manager.getNotificationChannel(NOTIFICATION_CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    applicationContext.getString(R.string.transfer_notification_channel),
                    NotificationManager.IMPORTANCE_LOW
                )
                manager.createNotificationChannel(channel)
            }
        }
    }
}

/**
 * Helper to open Android's battery optimization settings so Samsung One UI and other
 * OEM battery savers do not kill large background uploads (Blueprint Section 2 & Phase 4).
 */
object BatteryOptimizationHelper {
    fun openBatterySettings(context: Context) {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val resolved = intent.resolveActivity(context.packageManager)
        if (resolved != null) {
            context.startActivity(intent)
        } else {
            val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(appDetails)
        }
    }
}
