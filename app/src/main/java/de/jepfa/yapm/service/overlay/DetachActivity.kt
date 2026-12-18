package de.jepfa.yapm.service.overlay

import android.app.ActivityManager
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.util.Rational
import android.view.WindowManager
import android.widget.TextView
import androidx.core.content.ContextCompat
import de.jepfa.yapm.R
import de.jepfa.yapm.model.secret.Password
import de.jepfa.yapm.model.session.Session
import de.jepfa.yapm.service.PreferenceService
import de.jepfa.yapm.service.PreferenceService.PREF_OVERLAY_CLOSE_ALL
import de.jepfa.yapm.service.PreferenceService.PREF_OVERLAY_SHOW_USER
import de.jepfa.yapm.service.secret.AndroidKey
import de.jepfa.yapm.service.secret.SecretService
import de.jepfa.yapm.ui.BaseActivity
import de.jepfa.yapm.ui.SecureActivity
import de.jepfa.yapm.util.PasswordColorizer
import de.jepfa.yapm.util.getEncryptedExtra
import java.lang.ref.WeakReference

/**
 * Picture-in-Picture fallback/replacement for [OverlayShowingService] when
 * SYSTEM_ALERT_WINDOW is unavailable or restricted (e.g. Android 16+).
 */
class DetachActivity : BaseActivity() {

    private lateinit var contentView: TextView

    private var user = ""
    private var password = Password.empty()
    private var presentationMode = Password.FormattingStyle.DEFAULT
    private var multiLine = false

    private var pipRequested = false
    private var hasEnteredPip = false
    private var returningToApp = false
    private var closedByApp = false

    private val actionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_CYCLE_FORMAT -> {
                    presentationMode = if (multiLine) presentationMode.prev() else presentationMode.next()
                    updateContent()
                }
                ACTION_BACK_TO_APP -> returnToMainApp()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        setContentView(R.layout.activity_detach)
        contentView = findViewById(R.id.detach_content)

        if (!loadCredentialsFromIntent(intent)) {
            finishAndRemoveTask()
            return
        }

        activeDetachRef = WeakReference(this)
        ContextCompat.registerReceiver(
            this,
            actionReceiver,
            IntentFilter().apply {
                addAction(ACTION_CYCLE_FORMAT)
                addAction(ACTION_BACK_TO_APP)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        updateContent()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!loadCredentialsFromIntent(intent)) {
            finishAndRemoveTask()
            return
        }
        updateContent()
    }

    override fun onResume() {
        super.onResume()
        if (hasEnteredPip && !isInPictureInPictureMode) {
            returnToMainApp()
            return
        }
        if (!pipRequested && !isInPictureInPictureMode) {
            pipRequested = true
            callerActivityRef?.get()?.moveTaskToBack(true)
            enterPictureInPictureMode(buildPipParams())
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            hasEnteredPip = true
        }
    }

    override fun onStop() {
        super.onStop()
        if (hasEnteredPip && !returningToApp && !closedByApp && !isFinishing) {
            val closeAll = PreferenceService.getAsBool(PREF_OVERLAY_CLOSE_ALL, applicationContext)
            cleanupCredentials()
            if (closeAll) {
                Session.logout()
                finishMainAppTasks()
            }
            finishAndRemoveTask()
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(actionReceiver)
        } catch (_: IllegalArgumentException) {
            // Receiver was not registered (early exit on invalid intent)
        }
        if (activeDetachRef?.get() === this) {
            activeDetachRef = null
        }
        cleanupCredentials()
        super.onDestroy()
    }

    private fun loadCredentialsFromIntent(sourceIntent: Intent?): Boolean {
        password.clear()
        multiLine = PreferenceService.getAsBool(PreferenceService.PREF_PASSWD_WORDS_ON_NL, this)
        val encryptedPasswd = sourceIntent?.getEncryptedExtra(DetachHelper.EXTRA_PASSWD)
        if (encryptedPasswd == null || Session.isDenied() || Session.getMasterKeySK() == null) {
            return false
        }

        Session.disableAutomaticLocking()
        val transSK = SecretService.getAndroidSecretKey(AndroidKey.ALIAS_KEY_TRANSPORT, applicationContext)
        password = SecretService.decryptPassword(transSK, encryptedPasswd)

        val encryptedUser = sourceIntent.getEncryptedExtra(DetachHelper.EXTRA_USER)
        user = if (encryptedUser != null) {
            SecretService.decryptCommonString(transSK, encryptedUser)
        } else {
            ""
        }

        val formatted = PreferenceService.getAsBool(PreferenceService.PREF_PASSWD_SHOW_FORMATTED, this)
        val presentationModeIdx = sourceIntent.getIntExtra(DetachHelper.EXTRA_PRESENTATION_MODE, -1)
        presentationMode = if (presentationModeIdx == -1) {
            Password.FormattingStyle.createFromFlags(multiLine, formatted)
        } else {
            Password.FormattingStyle.entries[presentationModeIdx]
        }
        return true
    }

    private fun updateContent() {
        if (!Session.isDenied()) {
            Session.touch()
        }
        val showUser = PreferenceService.getAsBool(PREF_OVERLAY_SHOW_USER, applicationContext)
        contentView.typeface = Typeface.MONOSPACE
        contentView.text = if (showUser && user.isNotBlank()) {
            SpannableStringBuilder(user)
                .append(System.lineSeparator())
                .append(System.lineSeparator())
                .append(PasswordColorizer.spannableString(password, presentationMode, this))
        } else {
            PasswordColorizer.spannableString(password, presentationMode, this)
        }
    }

    private fun buildPipParams(): PictureInPictureParams {
        val cyclePendingIntent = PendingIntent.getBroadcast(
            this,
            REQ_CYCLE_FORMAT,
            Intent(ACTION_CYCLE_FORMAT).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val backPendingIntent = PendingIntent.getBroadcast(
            this,
            REQ_BACK_TO_APP,
            Intent(ACTION_BACK_TO_APP).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val actions = listOf(
            RemoteAction(
                Icon.createWithResource(this, R.drawable.ic_baseline_auto_awesome_24),
                getString(R.string.detach_cycle_format),
                getString(R.string.detach_cycle_format),
                cyclePendingIntent
            ),
            RemoteAction(
                Icon.createWithResource(this, R.drawable.ic_baseline_arrow_back_24_white),
                getString(R.string.detach_back_to_app),
                getString(R.string.detach_back_to_app),
                backPendingIntent
            )
        )

        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .setActions(actions)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setSeamlessResizeEnabled(false)
        }
        return builder.build()
    }

    private fun returnToMainApp() {
        returningToApp = true
        if (!Session.isDenied()) {
            Session.touch()
        }
        cleanupCredentials()
        bringMainTaskToFront()
        finishAndRemoveTask()
    }

    private fun closeFromApp() {
        closedByApp = true
        cleanupCredentials()
        finishAndRemoveTask()
    }

    private fun cleanupCredentials() {
        password.clear()
        user = ""
        Session.enableAutomaticLocking()
    }

    private fun bringMainTaskToFront() {
        val am = getSystemService(ACTIVITY_SERVICE) as? ActivityManager ?: return
        am.appTasks
            .firstOrNull { !isDetachTask(it) }
            ?.moveToFront()
    }

    private fun finishMainAppTasks() {
        val am = getSystemService(ACTIVITY_SERVICE) as? ActivityManager ?: return
        am.appTasks
            .filter { !isDetachTask(it) }
            .forEach { it.finishAndRemoveTask() }
    }

    private fun isDetachTask(task: ActivityManager.AppTask): Boolean {
        return task.taskInfo?.baseActivity?.className == DetachActivity::class.java.name
    }

    companion object {
        private const val ACTION_CYCLE_FORMAT = "de.jepfa.yapm.detach.ACTION_CYCLE_FORMAT"
        private const val ACTION_BACK_TO_APP = "de.jepfa.yapm.detach.ACTION_BACK_TO_APP"
        private const val REQ_CYCLE_FORMAT = 101
        private const val REQ_BACK_TO_APP = 102

        private var callerActivityRef: WeakReference<SecureActivity>? = null
        private var activeDetachRef: WeakReference<DetachActivity>? = null

        fun setCallerActivity(activity: SecureActivity) {
            callerActivityRef = WeakReference(activity)
        }

        fun closeActiveDetach() {
            activeDetachRef?.get()?.closeFromApp()
        }
    }
}
