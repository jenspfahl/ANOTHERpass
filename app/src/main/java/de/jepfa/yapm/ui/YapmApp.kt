package de.jepfa.yapm.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.appcompat.app.AppCompatDelegate
import com.yariksoffice.lingver.Lingver
import de.jepfa.yapm.database.YapmDatabase
import de.jepfa.yapm.database.repository.CredentialRepository
import de.jepfa.yapm.database.repository.LabelRepository
import de.jepfa.yapm.database.repository.UsernameTemplateRepository
import de.jepfa.yapm.database.repository.WebExtensionRepository
import de.jepfa.yapm.service.PreferenceService
import de.jepfa.yapm.service.secret.AndroidKey
import de.jepfa.yapm.service.secret.SecretService
import java.lang.ref.WeakReference
import java.util.*
import kotlin.collections.ArrayList
import de.jepfa.yapm.util.Logger

class YapmApp : Application() {

    val database by lazy { YapmDatabase.getDatabase(this) }
    val credentialRepository by lazy { CredentialRepository(database!!.credentialDao()) }
    val labelRepository by lazy { LabelRepository(database!!.labelDao()) }
    val usernameTemplateRepository by lazy { UsernameTemplateRepository(database!!.usernameTemplateDao()) }
    val webExtensionRepository by lazy { WebExtensionRepository(database!!.webExtensionDao()) }

    private var currentResumedActivityRef: WeakReference<Activity>? = null

    fun getCurrentResumedActivity(): Activity? {
        return currentResumedActivityRef?.get()?.takeUnless { it.isFinishing || it.isDestroyed }
    }

    override fun onCreate() {
        super.onCreate()

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {
                currentResumedActivityRef = WeakReference(activity)
            }
            override fun onActivityPaused(activity: Activity) {
                if (currentResumedActivityRef?.get() === activity) {
                    currentResumedActivityRef = null
                }
            }
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {
                if (currentResumedActivityRef?.get() === activity) {
                    currentResumedActivityRef = null
                }
            }
        })

        PreferenceService.initStorage(this.applicationContext)

        val darkMode = PreferenceService.getAsInt(PreferenceService.PREF_DARK_MODE, this.applicationContext)
        AppCompatDelegate.setDefaultNightMode(darkMode)

        // first thing after app start is to remove old transport key to get them exchanged / new generated
        SecretService.removeAndroidSecretKey(AndroidKey.ALIAS_KEY_TRANSPORT)

        val locale = getLocale()
        Logger.d("NLS", "use locale=$locale")

        Lingver.init(this, locale)
    }

     fun getLocale(): Locale {
        val language = PreferenceService.getAsString(PreferenceService.PREF_LANGUAGE, this)
         Logger.d("NLS", "preferred language is $language")

        return if (language == null || language == "default") getDefaultLocale(this)
        else Locale(language)
    }

    companion object {

        val SUPPORTED_LANGUAGES = listOf("en", "de", "nl", "cn", "es", "fr", "ru", "uk", "hi", "pt")

        fun getDefaultLocale(context: Context): Locale {
            // get default language if chosen
            var defaultValue: Locale
            val locales = context.resources.configuration.locales
            val systemLocales = ArrayList<Locale>()
            for (i in 0..locales.size()) {
                val locale = locales.get(i)
                if (locale != null && locale.country.isNotBlank()) { // to get the locales from the device settings
                    systemLocales.add(Locale(locale.language))
                }
            }


            defaultValue = systemLocales.firstOrNull { SUPPORTED_LANGUAGES.contains(it.language) }
                ?: Locale("en")

            Logger.d("NLS", "defaultValue=$defaultValue, avail=$locales, system=$systemLocales")
            return defaultValue
        }
    }
}
