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
import com.pdrive.shared.media.CameraBackupManager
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

    override suspend fun doWork(): Result {
        val controller = TransferRuntimeRegistry.current() ?: return Result.success()
        if (controller.state.value.isLocked) return Result.success()

        val stagingDir = File(applicationContext.filesDir, "camera_backup_staging").also { it.mkdirs() }
        val candidates = scanCameraMediaStore(stagingDir)
        if (candidates.isEmpty()) return Result.success()

        val backupManager = controller.createCameraBackupManager() ?: return Result.success()
        val summary = backupManager.scanAndEnqueue(candidates)
        // Clean up staged copies that were skipped (not referenced by any active/queued transfer)
        val activeSources = controller.listTransfers()
            .filter { it.state != "done" }
            .mapNotNull { runCatching { File(it.source).canonicalPath }.getOrNull() }
            .toSet()
        stagingDir.listFiles()?.forEach { file ->
            val path = runCatching { file.canonicalPath }.getOrNull()
            if (path != null && path !in activeSources) {
                file.delete()
            }
        }
        if (summary.queuedForUpload > 0) {
            TransferWorker.enqueueDrain(applicationContext)
        }
        return Result.success()
    }

    private fun scanCameraMediaStore(stagingDir: File): List<CameraMediaCandidate> {
        val result = mutableListOf<CameraMediaCandidate>()
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.SIZE
        )
        val selection = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        } else {
            null
        }
        val selectionArgs = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            arrayOf("%DCIM/Camera%")
        } else {
            null
        }

        val collections = listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "image/jpeg",
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "video/mp4"
        )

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

                    val safeName = com.pdrive.shared.security.PathSanitizer.sanitizeFileName(displayName)
                    val staged = com.pdrive.shared.security.PathSanitizer.safeChildFile(stagingDir, "${id}_$safeName")
                    val copied = runCatching {
                        if (!staged.isFile || staged.length() != sizeBytes) {
                            applicationContext.contentResolver.openInputStream(itemUri)?.use { input ->
                                staged.outputStream().use { output -> input.copyTo(output) }
                            }
                        }
                        staged.isFile
                    }.getOrDefault(false)

                    if (copied) {
                        result.add(
                            CameraMediaCandidate(
                                mediaUri = itemUri.toString(),
                                sourceFile = staged,
                                mime = mime,
                                modifiedMillis = modifiedMillis,
                                sizeBytes = sizeBytes
                            )
                        )
                    }
                }
            }
        }
        return result
    }
}
