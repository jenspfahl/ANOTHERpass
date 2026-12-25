package de.jepfa.yapm.usecase.vault

import android.content.Context
import de.jepfa.yapm.model.session.Session
import de.jepfa.yapm.service.PreferenceService
import de.jepfa.yapm.service.io.AutoBackupService
import de.jepfa.yapm.service.io.TempFileService
import de.jepfa.yapm.ui.SecureActivity
import de.jepfa.yapm.ui.YapmApp
import de.jepfa.yapm.usecase.BasicUseCase
import de.jepfa.yapm.util.ClipboardUtil

object LockVaultUseCase: BasicUseCase<SecureActivity>() {

    override fun execute(activity: SecureActivity): Boolean {
        Session.lock()
        TempFileService.clearSharesCache(activity)
        activity.closeOverlayDialogs()
        SecureActivity.SecretChecker.getOrAskForSecret(activity)
        ClipboardUtil.clearClips(activity)
        activity.finish()

        return true
    }

    fun lockAfterExternalInteractionIfEnabled(context: Context, immediate: Boolean = false) {
        val appContext = context.applicationContext
        if (!PreferenceService.getAsBool(PreferenceService.PREF_LOCK_AFTER_EXTERNAL_INTERACTION, true, appContext)) {
            return
        }
        if (immediate) {
            Session.lock()
            return
        }
        Session.scheduleDelayedLock(
            delayMillis = 3000L,
            awaitWork = { AutoBackupService.awaitPendingBackups() },
            onLockedOnMain = {
                val app = appContext as? YapmApp
                val activeActivity = app?.getCurrentResumedActivity() as? SecureActivity
                if (activeActivity != null && !activeActivity.isFinishing && !activeActivity.isDestroyed) {
                    TempFileService.clearSharesCache(appContext)
                    activeActivity.closeOverlayDialogs()
                    ClipboardUtil.clearClips(activeActivity)
                    SecureActivity.SecretChecker.getOrAskForSecret(activeActivity)
                    activeActivity.finish()
                }
            },
        )
    }
}