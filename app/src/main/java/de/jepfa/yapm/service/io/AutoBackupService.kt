package de.jepfa.yapm.service.io

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.documentfile.provider.DocumentFile
import com.google.android.material.snackbar.Snackbar
import de.jepfa.yapm.R
import de.jepfa.yapm.service.PreferenceService
import de.jepfa.yapm.service.PreferenceService.DATA_VAULT_AUTO_EXPORTED_AT
import de.jepfa.yapm.service.PreferenceService.PREF_INCLUDE_MASTER_KEY_IN_AUTO_BACKUP_FILE
import de.jepfa.yapm.service.PreferenceService.PREF_INCLUDE_MASTER_KEY_IN_BACKUP_FILE
import de.jepfa.yapm.service.PreferenceService.PREF_INCLUDE_SETTINGS_IN_AUTO_BACKUP_FILE
import de.jepfa.yapm.service.PreferenceService.PREF_INCLUDE_SETTINGS_IN_BACKUP_FILE
import de.jepfa.yapm.service.PreferenceService.PREF_REMINDER_DURATION
import de.jepfa.yapm.ui.YapmApp
import de.jepfa.yapm.ui.credential.ListCredentialsActivity
import de.jepfa.yapm.util.Constants
import de.jepfa.yapm.util.toastText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import de.jepfa.yapm.util.Logger
import java.util.concurrent.atomic.AtomicInteger

object AutoBackupService {

    private val backupFileCreationMutex = Mutex()
    private val pendingBackupCount = AtomicInteger(0)

    fun registerAutoBackupUri(context: Context, uri: Uri) {
        val contentResolver = context.contentResolver

        val takeFlags: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        contentResolver.takePersistableUriPermission(uri, takeFlags)

        PreferenceService.putString(PreferenceService.DATA_VAULT_AUTO_EXPORT_URI, uri.toString(), context)
    }

    fun isAutoBackupConfigured(context: Context) = getAutoBackupFile(context) != null

    fun getAutoBackupFile(context: Context): DocumentFile? {
        val destUriAsString = PreferenceService.getAsString(PreferenceService.DATA_VAULT_AUTO_EXPORT_URI, context) ?: return null
        val destUri = Uri.parse(destUriAsString)

        return DocumentFile.fromSingleUri(context, destUri)
    }

    fun autoExportVault(context: Context) {
        if (isAutoBackupConfigured(context)) {
            autoExportVault(context) {}
        }
    }

    fun autoExportVault(
        context: Context,
        showFailureSnackbar: Boolean = true,
        postHandler: (Boolean) -> Unit,
    ) {
        val appContext = context.applicationContext
        pendingBackupCount.incrementAndGet()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                backupFileCreationMutex.withLock {
                    Logger.d("IOM", "work")
                    val success = autoExportVaultSync(appContext)

                    // artificial sleep to give the system to handle the file write
                    delay(2000)


                    Logger.d("IOM", "done")

                    CoroutineScope(Dispatchers.Main).launch {
                        if (success) {
                            toastText(appContext, R.string.auto_export_done)
                        } else if (!showFailureSnackbar || !showFailureSnackbar(appContext)) {
                            toastText(appContext, R.string.auto_export_failed)
                        }

                        postHandler(success)
                    }
                }
            } finally {
                pendingBackupCount.decrementAndGet()
            }
        }
    }

    suspend fun awaitPendingBackups() {
        while (pendingBackupCount.get() > 0) {
            delay(100)
        }
        backupFileCreationMutex.withLock {
            // Wait for any in-flight backup write and internal delay to finish
        }
    }

    private fun showFailureSnackbar(context: Context): Boolean {
        val app = context.applicationContext as? YapmApp
        val activity = app?.getCurrentResumedActivity()
            ?: (context as? Activity)?.takeUnless { it.isFinishing || it.isDestroyed }
            ?: return false

        val anchorView = activity.findViewById<View>(R.id.content_list_credentials)
            ?: activity.findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0)
            ?: activity.findViewById<View>(android.R.id.content)
            ?: return false

        val duration = PreferenceService.getAsInt(PREF_REMINDER_DURATION, activity)
            .takeIf { it != 0 } ?: 10_000

        val snackbar = Snackbar.make(
            anchorView,
            R.string.auto_export_failed,
            duration,
        )
        snackbar.view.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
            ?.apply {
                maxLines = 3
            }
        snackbar.setAction(R.string.configure) {
            val intent = Intent(activity, ListCredentialsActivity::class.java)
            intent.action = Constants.ACTION_OPEN_AUTO_BACKUP_DIALOG
            activity.startActivity(intent)
        }
        snackbar.show()
        return true
    }

    private fun autoExportVaultSync(context: Context): Boolean {

        val backupFile = getAutoBackupFile(context)

        if (backupFile!= null && backupFile.canWrite()) {
            val includeMasterKeyDefault = PreferenceService.getAsBool(
                PREF_INCLUDE_MASTER_KEY_IN_BACKUP_FILE, true, context
            )
            val includeMasterKey = PreferenceService.getAsBool(
                PREF_INCLUDE_MASTER_KEY_IN_AUTO_BACKUP_FILE, includeMasterKeyDefault, context
            )

            val includePrefsDefault =
                PreferenceService.getAsBool(PREF_INCLUDE_SETTINGS_IN_BACKUP_FILE, true, context)
            val includePrefs = PreferenceService.getAsBool(
                PREF_INCLUDE_SETTINGS_IN_AUTO_BACKUP_FILE, includePrefsDefault, context
            )

            val success = VaultExportService.createVaultFile(context, context.applicationContext as YapmApp, includeMasterKey, includePrefs, backupFile.uri)
            if (success) {
                PreferenceService.putCurrentDate(DATA_VAULT_AUTO_EXPORTED_AT, context)
                return true
            }
            else {
                Logger.w("IO", "cannot create auto-backup file")
                return false
            }

        }
        else {
            Logger.w("IO", "cannot auto-backup")
            return false
        }

    }
}