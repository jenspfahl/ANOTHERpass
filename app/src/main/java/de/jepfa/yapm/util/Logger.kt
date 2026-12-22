package de.jepfa.yapm.util

import android.util.Log
import de.jepfa.yapm.util.Constants.LOG_PREFIX

/**
 * Wrapper around [android.util.Log] that consistently prepends [LOG_PREFIX] to every log tag.
 */
object Logger {

    fun v(tag: String, msg: String, tr: Throwable? = null): Int =
        if (tr != null) Log.v(LOG_PREFIX + tag, msg, tr) else Log.v(LOG_PREFIX + tag, msg)

    fun d(tag: String, msg: String, tr: Throwable? = null): Int =
        if (tr != null) Log.d(LOG_PREFIX + tag, msg, tr) else Log.d(LOG_PREFIX + tag, msg)

    fun i(tag: String, msg: String, tr: Throwable? = null): Int =
        if (tr != null) Log.i(LOG_PREFIX + tag, msg, tr) else Log.i(LOG_PREFIX + tag, msg)

    fun w(tag: String, msg: String, tr: Throwable? = null): Int =
        if (tr != null) Log.w(LOG_PREFIX + tag, msg, tr) else Log.w(LOG_PREFIX + tag, msg)

    fun w(tag: String, tr: Throwable): Int =
        Log.w(LOG_PREFIX + tag, tr)

    fun e(tag: String, msg: String, tr: Throwable? = null): Int =
        if (tr != null) Log.e(LOG_PREFIX + tag, msg, tr) else Log.e(LOG_PREFIX + tag, msg)
}
