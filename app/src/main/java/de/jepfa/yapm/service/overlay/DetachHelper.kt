package de.jepfa.yapm.service.overlay

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.appcompat.app.AlertDialog
import de.jepfa.yapm.R
import de.jepfa.yapm.model.encrypted.Encrypted
import de.jepfa.yapm.model.secret.Key
import de.jepfa.yapm.model.secret.Password
import de.jepfa.yapm.service.PreferenceService
import de.jepfa.yapm.service.secret.AndroidKey
import de.jepfa.yapm.service.secret.SecretService
import de.jepfa.yapm.ui.SecureActivity
import de.jepfa.yapm.util.PermissionChecker
import de.jepfa.yapm.util.putEncryptedExtra

object DetachHelper {
    val EXTRA_PASSWD = "password"
    val EXTRA_USER = "user"
    val EXTRA_PRESENTATION_MODE = "presentationMode"

    fun detachPassword(
        activity: SecureActivity,
        encUser: Encrypted,
        encPassword: Encrypted,
        obfuscationKey: Key?,
        formattingStyle: Password.FormattingStyle?
    ): Boolean {
        val supportsPip = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        val usePip = supportsPip && PreferenceService.getAsBool(
            PreferenceService.PREF_OVERLAY_USE_PIP,
            true,
            activity
        )

        if (!usePip && !PermissionChecker.hasOverlayPermission(activity)) {
            AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.title_missing_overlay_permission))
                .setMessage(activity.getString(R.string.message_missing_overlay_permission))
                .setPositiveButton(activity.getString(R.string.open_overlay_permission)) { _, _ ->
                    val intent = Intent()
                    intent.action = Settings.ACTION_MANAGE_OVERLAY_PERMISSION
                    intent.data = Uri.parse("package:" + activity.applicationInfo.packageName)
                    activity.startActivity(intent)
                }
                .setNegativeButton(R.string.close) { dialogInterface, _ -> dialogInterface.cancel() }
                .show()
            return false
        }

        activity.masterSecretKey?.let { key ->
            val user = SecretService.decryptCommonString(key, encUser)
            val password = SecretService.decryptPassword(key, encPassword)
            obfuscationKey?.let {
                password.deobfuscate(it)
            }
            val transSK = SecretService.getAndroidSecretKey(AndroidKey.ALIAS_KEY_TRANSPORT, activity)
            val encTransportPassword = SecretService.encryptPassword(transSK, password)

            val targetClass = if (usePip) DetachActivity::class.java else OverlayShowingService::class.java
            val intent = Intent(activity, targetClass)
            intent.putEncryptedExtra(EXTRA_PASSWD, encTransportPassword)

            if (user.isNotBlank()) {
                val encTransportUser = SecretService.encryptCommonString(transSK, user)
                intent.putEncryptedExtra(EXTRA_USER, encTransportUser)
            }

            intent.putExtra(EXTRA_PRESENTATION_MODE, formattingStyle?.ordinal)

            if (usePip) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                DetachActivity.setCallerActivity(activity)
                activity.startActivity(intent)
            } else {
                activity.startService(intent)
                activity.moveTaskToBack(true)
            }
            password.clear()
        }
        return true
    }
}