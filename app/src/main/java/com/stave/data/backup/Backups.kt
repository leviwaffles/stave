package com.stave.data.backup

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.stave.R
import com.stave.data.archive.StaveArchive
import com.stave.data.settings.BackupFrequency
import com.stave.data.settings.SettingsStore
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** A backup that's running now: how far it has got. */
data class BackupProgress(val done: Int, val total: Int)

sealed interface BackupStatus {
    data class Running(val progress: BackupProgress) : BackupStatus
    data object Succeeded : BackupStatus
    data class Failed(val message: String) : BackupStatus
}

/**
 * Whole-library backups as `.stave` files. A backup runs as a WorkManager job (so it finishes
 * even if you leave the app), either into a file you just picked or into the folder chosen for
 * automatic backups, where only the newest few are kept.
 */
@Singleton
class BackupManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsStore,
) {
    private val workManager get() = WorkManager.getInstance(context)

    /** Backs up now: into [target] (a file from the system's save dialog) or, if null, the backup folder. */
    fun backUpNow(target: Uri? = null) {
        val work = OneTimeWorkRequestBuilder<BackupWorker>()
            .setInputData(workDataOf(BackupWorker.KEY_TARGET to target?.toString(), BackupWorker.KEY_MANUAL to true))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        workManager.enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, work)
    }

    /** The latest "back up now" job, while it runs and just after. */
    val status: Flow<BackupStatus?> = workManager.getWorkInfosForUniqueWorkFlow(NOW).map { infos ->
        val info = infos.lastOrNull() ?: return@map null
        when (info.state) {
            WorkInfo.State.SUCCEEDED -> BackupStatus.Succeeded
            WorkInfo.State.FAILED -> BackupStatus.Failed(info.outputData.getString(BackupWorker.KEY_ERROR) ?: "The backup didn't finish")
            WorkInfo.State.CANCELLED -> null
            else -> BackupStatus.Running(BackupProgress(info.progress.getInt(BackupWorker.KEY_DONE, 0), info.progress.getInt(BackupWorker.KEY_TOTAL, 0)))
        }
    }

    /** Remembers the folder for automatic backups, keeping Stave's access to it across restarts. */
    suspend fun setFolder(tree: Uri?) {
        val old = settings.settings.first().backupFolder
        if (old != null && old != tree?.toString()) {
            runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(old), RW) }
        }
        tree?.let { context.contentResolver.takePersistableUriPermission(it, RW) }
        settings.update { it.copy(backupFolder = tree?.toString(), lastBackupError = "") }
        reschedule()
    }

    suspend fun setFrequency(f: BackupFrequency) {
        settings.update { it.copy(backupFrequency = f) }
        reschedule()
    }

    /** Matches the periodic job to the settings. Safe to call at every app start. */
    suspend fun reschedule() {
        val s = settings.settings.first()
        if (s.backupFrequency == BackupFrequency.OFF || s.backupFolder == null) {
            workManager.cancelUniqueWork(AUTO)
            return
        }
        val request = PeriodicWorkRequestBuilder<BackupWorker>(s.backupFrequency.days.toLong(), TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
            // First run soon, then on schedule counting from the last backup.
            .setInitialDelay(if (s.lastBackupAt == 0L) 1 else (s.backupFrequency.days * 24L - hoursSince(s.lastBackupAt)).coerceAtLeast(0), TimeUnit.HOURS)
            .build()
        workManager.enqueueUniquePeriodicWork(AUTO, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** The folder's name as the system shows it, e.g. "Backups". */
    fun folderName(tree: String): String = runCatching {
        val uri = Uri.parse(tree)
        val doc = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
        context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: "Chosen folder"

    private fun hoursSince(t: Long) = ((System.currentTimeMillis() - t) / 3_600_000).coerceAtLeast(0)

    companion object {
        const val NOW = "backup-now"
        const val AUTO = "backup-auto"
        const val RW = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        const val PREFIX = "Stave backup "

        /** "Stave backup 2026-10-22 1030.stave": sorts by date as plain text. */
        fun fileName(now: Long = System.currentTimeMillis()) =
            PREFIX + SimpleDateFormat("yyyy-MM-dd HHmm", Locale.ROOT).format(Date(now)) + "." + StaveArchive.EXTENSION

        /** Which backups to delete so only the newest [keep] remain. */
        fun toPrune(names: List<String>, keep: Int): List<String> =
            names.filter { it.startsWith(PREFIX) && it.endsWith("." + StaveArchive.EXTENSION) }.sortedDescending().drop(keep)
    }
}

@HiltWorker
class BackupWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val archive: StaveArchive,
    private val settings: SettingsStore,
) : CoroutineWorker(context, params) {
    private val resolver get() = applicationContext.contentResolver

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        val s = settings.settings.first()
        val picked = inputData.getString(KEY_TARGET)?.let(Uri::parse)
        // A big library takes a while: show it as ongoing work (not allowed from the background on newer Android; then it simply runs).
        runCatching { setForeground(getForegroundInfo()) }

        var created: Uri? = null
        try {
            val target = picked ?: run {
                val tree = s.backupFolder?.let(Uri::parse) ?: return@withContext fail("Choose a folder for backups first", manual)
                if (resolver.persistedUriPermissions.none { it.uri == tree && it.isWritePermission }) {
                    return@withContext fail("Stave can no longer write to the backup folder. Choose it again in Settings.", manual)
                }
                val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                DocumentsContract.createDocument(resolver, parent, "application/octet-stream", BackupManager.fileName())
                    ?.also { created = it }
                    ?: return@withContext fail("Couldn't create a file in the backup folder", manual)
            }
            val out = resolver.openOutputStream(target, "wt") ?: return@withContext fail("Couldn't open the backup file", manual)
            out.use { archive.writeLibrary(it) { done, total -> setProgressAsync(workDataOf(KEY_DONE to done, KEY_TOTAL to total)) } }
            if (picked == null) prune(Uri.parse(s.backupFolder), s.backupKeep)
            settings.update { it.copy(lastBackupAt = System.currentTimeMillis(), lastBackupError = "") }
            Result.success()
        } catch (e: Exception) {
            // Don't leave half a backup behind looking like a good one.
            created?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
            fail(e.message?.takeIf { it.isNotBlank() } ?: "The backup didn't finish", manual)
        }
    }

    private suspend fun fail(message: String, manual: Boolean): Result {
        settings.update { it.copy(lastBackupError = message) }
        if (!manual) notifyFailure(message)
        return Result.failure(workDataOf(KEY_ERROR to message))
    }

    /** Deletes older backups in the folder so only the newest [keep] remain. */
    private fun prune(tree: Uri, keep: Int) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val found = HashMap<String, String>() // name -> document id
        resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) found[c.getString(1)] = c.getString(0)
        }
        BackupManager.toPrune(found.keys.toList(), keep).forEach { name ->
            runCatching { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, found.getValue(name))) }
        }
    }

    private fun channel(nm: NotificationManager) {
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, applicationContext.getString(R.string.backup_channel), NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun notifyFailure(message: String) {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        channel(nm)
        val open = applicationContext.packageManager.getLaunchIntentForPackage(applicationContext.packageName)
        val tap = open?.let { android.app.PendingIntent.getActivity(applicationContext, 0, it, android.app.PendingIntent.FLAG_IMMUTABLE) }
        runCatching {
            nm.notify(
                FAILED_ID,
                NotificationCompat.Builder(applicationContext, CHANNEL)
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setContentTitle("Automatic backup didn't run")
                    .setContentText(message)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                    .setContentIntent(tap)
                    .setAutoCancel(true)
                    .build(),
            )
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        channel(nm)
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Backing up your library")
            .setOngoing(true)
            .setProgress(0, 0, true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFICATION_ID, notification)
    }

    companion object {
        const val KEY_TARGET = "target"
        const val KEY_MANUAL = "manual"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_ERROR = "error"
        private const val CHANNEL = "backups"
        private const val NOTIFICATION_ID = 4201
        private const val FAILED_ID = 4202
    }
}
