package de.jepfa.yapm.service.nfc

import android.content.Context
import android.content.Intent
import android.nfc.*
import android.os.Parcelable
import android.util.Log
import de.jepfa.yapm.ui.BaseActivity
import de.jepfa.yapm.ui.BaseFragment
import de.jepfa.yapm.ui.nfc.NfcActivity
import de.jepfa.yapm.util.Constants.LOG_PREFIX
import de.jepfa.yapm.util.DebugInfo

/**
 * Inspired by https://proandroiddev.com/working-with-nfc-tags-on-android-c1e5af47a3db
 */
object NfcService {

    fun getNfcAdapter(context: Context?): NfcAdapter? {
        if (context == null) return null
        val nfcManager = context.getSystemService(Context.NFC_SERVICE) as NfcManager
        return nfcManager.defaultAdapter
    }

    fun isNfcAvailable(context: Context?): Boolean {
        val adapter = getNfcAdapter(context)
        return adapter != null
    }

    fun isNfcEnabled(context: Context?): Boolean {
        val adapter = getNfcAdapter(context)
        return adapter != null && adapter.isEnabled
    }

    fun getNdefTag(intent: Intent, activity: BaseActivity, readPlainText: Boolean = false): NdefTag? {
        val tagFromIntent: Tag = intent.getParcelableExtra(NfcAdapter.EXTRA_TAG) ?: return null

        try {
            val messages = intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES)
            val data = messages?.run { getData(this, activity, readPlainText) }
            return NdefTag(tagFromIntent, data)
        } catch (e: FormatException) {
            DebugInfo.logException("NFC", "Unsupported tag tapped", e)
            return null
        }
    }

    fun createNdefMessage(activity: BaseActivity, payload: ByteArray, withAppRecord: Boolean) : NdefMessage {
        val mimeType = (
                if (withAppRecord)
                    getMimeType(activity)
                else
                    "text/plain")
        val dataRecord = NdefRecord.createMime(mimeType, payload)

        return NdefMessage(dataRecord)

    }

    private fun getData(rawMessages: Array<Parcelable>, activity: BaseActivity, readPlainText: Boolean): String {
        val sb = StringBuilder()
        for (i in rawMessages.indices) {
            val message = rawMessages[i] as NdefMessage
            message.records.forEach { record ->
                if (record.tnf == NdefRecord.TNF_MIME_MEDIA) {
                    // only consider own mime types
                    val mimeType = record.toMimeType()
                    if (mimeType == getMimeType(activity)
                        || mimeType == getLegacyMimeType(activity)
                        || (readPlainText && mimeType == "text/plain")) {
                        val data = String(record.payload)
                        sb.append(data)
                    }
                }
            }
        }

        return sb.toString()
    }


    private fun getMimeType(activity: BaseActivity) =
        "application/${activity.getApp().packageName}"

    private fun getLegacyMimeType(activity: BaseActivity) =
        "appliation/${activity.getApp().packageName}"


    fun scanNfcTag(fragment: BaseFragment, readPlainText: Boolean = false) {
        fragment.getBaseActivity()?.let {
            val intent = Intent(it, NfcActivity::class.java)

            //forward stuff
            fragment.activity?.intent?.let { activityIntent ->
                intent.action = activityIntent.action
                intent.putExtras(activityIntent)
            }

            intent.putExtra(NfcActivity.EXTRA_MODE, NfcActivity.EXTRA_MODE_RO)
            intent.putExtra(NfcActivity.EXTRA_NO_SESSION_CHECK, true)
            intent.putExtra(NfcActivity.EXTRA_READ_PLAIN_TEXT, readPlainText)

            fragment.startActivityForResult(intent, NfcActivity.ACTION_READ_NFC_TAG)
        }
    }

    fun scanNfcTag(activity: BaseActivity, readPlainText: Boolean = false) {

        val intent = Intent(activity, NfcActivity::class.java)

        //forward stuff
        intent.action = activity.intent.action
        intent.putExtras(activity.intent)

        intent.putExtra(NfcActivity.EXTRA_MODE, NfcActivity.EXTRA_MODE_RO)
        intent.putExtra(NfcActivity.EXTRA_NO_SESSION_CHECK, true)
        intent.putExtra(NfcActivity.EXTRA_READ_PLAIN_TEXT, readPlainText)

        activity.startActivityForResult(intent, NfcActivity.ACTION_READ_NFC_TAG)
    }

}