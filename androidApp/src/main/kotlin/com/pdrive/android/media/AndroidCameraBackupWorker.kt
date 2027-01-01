package com.pdrive.android.media

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pdrive.android.transfer.TransferRuntimeRegistry
import com.pdrive.android.transfer.TransferWorker
import com.pdrive.shared.media.CameraMediaCandidate
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Periodic Android WorkManager worker for Camera Backup (Blueprint Phase 6).
 * Scans MediaStore Images/Videos (DCIM/Camera), deduplicates via keyed content HMAC,
 * and enqueues only new photos/videos into the encrypted upload queue.
 */
class AndroidCameraBackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val UNIQUE_PERIODIC_WORK = "pdrive_camera_backup"

        fun schedulePeriodicBackup(
            context: Context,
            wifiOnly: Boolean = true,
            requireCharging: Boolean = false
        ) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .setRequiresCharging(requireCharging)
                .build()

            val request = PeriodicWorkRequestBuilder<AndroidCameraBackupWorker>(1, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }

    override suspend fun doWork(): Result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            runScan()
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            Result.retry()
        }
    }

    private suspend fun runScan(): Result {
        val controller = TransferRuntimeRegistry.current() ?: return Result.retry()
        val manager = controller.createCameraBackupManager() ?: return Result.retry()
        val staging = File(applicationContext.filesDir, "camera_backup_staging").apply { mkdirs() }
        val transfers = controller.listTransfers().filter { it.state != "done" && File(it.source).parentFile == staging }
        val referenced = transfers.filter { File(it.source).isFile }.map { it.source }.toSet()
        staging.listFiles()?.filter { it.absolutePath !in referenced }?.forEach { it.delete() }
        // Only count actively queued/uploading/waiting files toward the staging cap so 4 paused or
        // failed items never permanently block new photos (disk usableSpace check still protects storage).
        val activeStates = setOf("queued", "uploading", "waiting")
        val active = transfers.filter { it.state in activeStates && File(it.source).isFile }.map { it.source }.toSet()
        var pending = active.size
        if (pending > 0) TransferWorker.enqueueDrain(applicationContext)
        // Bound storage while offline. Check confirmed URIs before opening media streams.
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.SIZE
        )
        @Suppress("DEPRECATION")
        val selection = if (android.os.Build.VERSION.SDK_INT >= 29) {
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ?"
        } else {
            "${MediaStore.MediaColumns.DATA} LIKE ?"
        }
        val selectionArgs = if (android.os.Build.VERSION.SDK_INT >= 29) {
            arrayOf("DCIM/Camera/")
        } else {
            arrayOf("%/DCIM/Camera/%")
        }

        val collections = listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "image/jpeg",
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "video/mp4"
        )

        var lowSpace = false
        for ((collectionUri, fallbackMime) in collections) {
            applicationContext.contentResolver.query(
                collectionUri,
                projection,
                selection,
                selectionArgs,
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val modCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val displayName = cursor.getString(nameCol) ?: "camera_$id"
                    val mime = cursor.getString(mimeCol) ?: fallbackMime
                    val modifiedMillis = cursor.getLong(modCol) * 1000L
                    val sizeBytes = cursor.getLong(sizeCol)
                    val itemUri = ContentUris.withAppendedId(collectionUri, id)

                    if (isStopped || controller.state.value.isLocked || TransferRuntimeRegistry.current() !== controller)
                        return Result.retry()
                    if (sizeBytes <= 0 || manager.confirmed(itemUri.toString(), modifiedMillis, sizeBytes)) continue
                    if (pending >= 4) return Result.retry()
                    val headroom = 160L * 1024 * 1024 // encrypted chunk, TDLib copy, safety margin
                    if (sizeBytes > staging.usableSpace - headroom) {
                        lowSpace = true
                        continue
                    }
                    val safeName = com.pdrive.shared.security.PathSanitizer.sanitizeFileName(displayName)
                    val staged = File(staging, "${collectionUri.lastPathSegment}_${id}_${modifiedMillis}_${sizeBytes}_${fallbackMime.substringBefore('/')}")
                    if (staged.absolutePath in active) continue
                    try {
                        val copied = applicationContext.contentResolver.openInputStream(itemUri)?.use { input ->
                            staged.outputStream().use { output -> input.copyTo(output) }
                        }
                        if (copied != sizeBytes) return Result.retry()
                        val candidate = CameraMediaCandidate(itemUri.toString(), staged, mime, modifiedMillis, sizeBytes, safeName)
                        if (manager.scanAndEnqueue(listOf(candidate)).queuedForUpload > 0) {
                            pending++
                            TransferWorker.enqueueDrain(applicationContext)
                        }
                    } finally {
                        if (controller.listTransfers().none { it.source == staged.absolutePath && it.state != "done" }) {
                            staged.delete()
                        }
                    }
                }
            }
        }
        return if (lowSpace) Result.retry() else Result.success()
    }
}
