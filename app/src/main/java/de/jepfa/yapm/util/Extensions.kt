package de.jepfa.yapm.util

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.util.Base64
import android.util.Log
import androidx.credentials.webauthn.Cbor
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import de.jepfa.yapm.model.encrypted.Encrypted
import de.jepfa.yapm.util.Constants.LOG_PREFIX
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.PublicKey
import java.security.interfaces.ECPublicKey
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.floor

fun Bundle?.getEncrypted(key: String): Encrypted? {

    val value = this?.getString(key)

    if (value != null) {
        return Encrypted.fromBase64String(value)
    }
    else {
        return null
    }
}

fun Bundle.putEncrypted(key: String, encrypted: Encrypted) {
    this.putString(key, encrypted.toBase64String())
}

fun Intent.getEncryptedExtra(key: String, default: Encrypted): Encrypted {
    val value = this.getStringExtra(key) ?: return default
    return Encrypted.fromBase64String(value)
}

fun Intent.getEncryptedExtra(key: String): Encrypted? {
    val value = this.getStringExtra(key) ?: return null
    return Encrypted.fromBase64String(value)
}

fun Intent.putEncryptedExtra(key: String, encrypted: Encrypted) {
    this.putExtra(key, encrypted.toBase64String())
}

fun Intent.getIntExtra(key: String): Int? {
    val value = this.getIntExtra(key, -1)
    return if (value != -1) value else null
}

fun StringBuilder.addFormattedLine(label: String, data: Any?): StringBuilder {
    return append(label)
        .append(": ")
        .append(data ?: "")
        .append(System.lineSeparator())
}

fun StringBuilder.addNewLine(): StringBuilder {
    return append(System.lineSeparator())
}

fun Long.toDate(): Date {
    return Date(this)
}

fun Date.toSimpleDateTimeFormat(): String {
    val f =
        SimpleDateFormat.getDateTimeInstance(
            SimpleDateFormat.MEDIUM,
            SimpleDateFormat.MEDIUM,
            Locale.getDefault(Locale.Category.FORMAT))
    return f.format(this)
}

fun Date.toSimpleDateFormat(): String {
    val f =
        SimpleDateFormat.getDateInstance(
            SimpleDateFormat.MEDIUM,
            Locale.getDefault(Locale.Category.FORMAT))
    return f.format(this)
}

fun String.fromSimpleDateFormat(): Date? {
    val f = SimpleDateFormat("yyyy-MM-dd")
    return try {
        f.parse(this)
    } catch (e: Exception) {
        val f =
            SimpleDateFormat.getDateInstance(
                SimpleDateFormat.MEDIUM,
                Locale.getDefault(Locale.Category.FORMAT))
        try {
            f.parse(this)
        } catch (e: Exception) {
            Log.w(LOG_PREFIX + "PRSE", "Cannot parse $this")
            null
        }
    }
}

fun Date.toSimpleTimeFormat(): String {
    val f =
        SimpleDateFormat.getTimeInstance(
            SimpleDateFormat.SHORT,
            Locale.getDefault(Locale.Category.FORMAT))
    return f.format(this)
}

fun Date.removeTime(): Date {
    val cal = Calendar.getInstance()
    cal.time = this
    cal[Calendar.HOUR_OF_DAY] = 0
    cal[Calendar.MINUTE] = 0
    cal[Calendar.SECOND] = 0
    cal[Calendar.MILLISECOND] = 0
    return cal.time
}

fun Date.removeSeconds(): Date {
    val cal = Calendar.getInstance()
    cal.time = this
    cal[Calendar.SECOND] = 0
    cal[Calendar.MILLISECOND] = 0
    return cal.time
}

fun Date.yesterday(): Date {
    return addDays(-1)
}

fun Date.tomorrow(): Date {
    return addDays(1)
}

fun Date.addDays(days: Int): Date {
    val cal = Calendar.getInstance()
    cal.time = this
    cal.add(Calendar.DATE, days)
    return cal.time
}

fun Date.addMonths(months: Int): Date {
    val cal = Calendar.getInstance()
    cal.time = this
    cal.add(Calendar.MONTH, months)
    return cal.time
}

fun Double.toReadableFormat(): String {
    val f = NumberFormat.getInstance(Locale.getDefault(Locale.Category.FORMAT))
    return f.format(floor(this))
}

fun Int.toReadableFormat(): String {
    val f = NumberFormat.getInstance(Locale.getDefault(Locale.Category.FORMAT))
    return f.format(this)
}

fun Long.toReadableFormat(): String {
    val f = NumberFormat.getInstance(Locale.getDefault(Locale.Category.FORMAT))
    return f.format(this)
}

fun Double.toExponentFormat(): String {
    val symbols = DecimalFormatSymbols.getInstance(Locale.getDefault(Locale.Category.FORMAT));
    val f = DecimalFormat("0.0E0", symbols)
    return f.format(this)
}

fun UUID.toBase64String(): String {
    val byteArray = ByteBuffer.allocate(16)
        .putLong(this.mostSignificantBits)
        .putLong(this.leastSignificantBits)
        .array()
    return Base64.encodeToString(byteArray, Base64.NO_PADDING or Base64.NO_WRAP)
}

fun UUID.toReadableString(): String {
    return shortenBase64String (this.toBase64String())
}

fun String.toUUIDFromBase64String(): UUID {
    try {
        val dec = Base64.decode(this, Base64.NO_PADDING or Base64.NO_WRAP)

        if (dec.size != 16) {
            throw IllegalArgumentException("UUIDs can only be created from 128bit")
        }
        val buf = ByteBuffer.allocate(16).put(dec)
        return UUID(buf.getLong(0), buf.getLong(8))
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("Invalid Base64 sequence", e)
    }
}

fun String.toUUIDOrNull(): UUID? {
    return try {
        UUID.fromString(this)
    } catch (e: Exception) {
        null
    }
}


fun Double.secondsToYear(): Double {
    return this / 60 / 60 / 24 / 365
}

fun <T> LiveData<T>.observeOnce(lifecycleOwner: LifecycleOwner, observer: Observer<T>) {
    observe(lifecycleOwner, object : Observer<T> {
        override fun onChanged(t: T) {
            observer.onChanged(t)
            removeObserver(this)
        }
    })
}

fun ByteArray.sha256(): ByteArray {
    val md = MessageDigest.getInstance("SHA-256")
    return md.digest(this)
}


fun ByteArray.toHex(separator: String = ""): String = joinToString(separator) { eachByte ->
    "%02x".format(eachByte)
}

fun ByteArray.toBase64StringUrlSafe(): String {
    return Base64.encodeToString(
        this,
        Base64.NO_PADDING or Base64.NO_WRAP or Base64.URL_SAFE
    )
}


@SuppressLint("RestrictedApi")
fun ECPublicKey.coseEncode(): ByteArray {
    val point = this.w
    val x = point.affineX.toUnsignedFixedLengthBytes(32)
    val y = point.affineY.toUnsignedFixedLengthBytes(32)
    // CTAP2 canonical CBOR order for these keys: 1 (0x01), 3 (0x03), -1 (0x20), -2 (0x21), -3 (0x22)
    val coseKey = linkedMapOf<Int, Any>(
        1 to 2,   // kty: EC2
        3 to -7,  // alg: ES256
        -1 to 1,  // crv: P-256
        -2 to x,
        -3 to y,
    )
    return Cbor().encode(coseKey)
}

fun BigInteger.toUnsignedFixedLengthBytes(length: Int): ByteArray {
    val bytes = this.toByteArray()
    return when {
        bytes.size == length -> bytes
        bytes.size > length -> bytes.copyOfRange(bytes.size - length, bytes.size)
        else -> ByteArray(length).also { padded ->
            System.arraycopy(bytes, 0, padded, length - bytes.size, bytes.size)
        }
    }
}

