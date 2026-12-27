package io.github.arpit92k.fortuna.platform

import android.content.Intent
import android.net.Uri
import android.os.Build

/**
 * An incoming change-request payload opened in or shared to Fortuna (UF-20, step 36).
 * Held only until Fortuna is unlocked; nothing is read from the file or encrypted
 * store while locked, and nothing is saved until the user reviews and confirms.
 */
sealed interface IncomingAgentPayload {
    /** A `content://` or `file://` URI from ACTION_VIEW or ACTION_SEND. */
    data class UriLocation(val uri: String) : IncomingAgentPayload

    /** Raw JSON text shared via ACTION_SEND (EXTRA_TEXT). */
    data class Text(val text: String) : IncomingAgentPayload
}

/** Extracts an [IncomingAgentPayload] from an Android [Intent], or null if not a share/open intent. */
fun incomingPayloadFrom(intent: Intent?): IncomingAgentPayload? {
    if (intent == null) return null
    val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
    } else {
        @Suppress("DEPRECATION")
        intent.getParcelableExtra(Intent.EXTRA_STREAM)
    }
    val clipUri: Uri? = intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
    return parseIncomingAgentPayload(
        action = intent.action,
        launchedFromHistory = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0,
        dataUri = intent.data?.toString(),
        streamUri = streamUri?.toString(),
        clipUri = clipUri?.toString(),
        sharedText = intent.getStringExtra(Intent.EXTRA_TEXT),
    )
}

/**
 * Pure intent-field parser so Share-to-Fortuna routing can be tested on the JVM
 * without Android framework mocks.
 */
fun parseIncomingAgentPayload(
    action: String?,
    launchedFromHistory: Boolean,
    dataUri: String?,
    streamUri: String?,
    clipUri: String?,
    sharedText: String?,
): IncomingAgentPayload? {
    if (launchedFromHistory) return null
    return when (action) {
        Intent.ACTION_VIEW -> dataUri?.takeIf(::isSupportedUri)?.let(IncomingAgentPayload::UriLocation)
        Intent.ACTION_SEND -> {
            val uri = streamUri?.takeIf(::isSupportedUri) ?: clipUri?.takeIf(::isSupportedUri)
            when {
                uri != null -> IncomingAgentPayload.UriLocation(uri)
                !sharedText.isNullOrBlank() -> IncomingAgentPayload.Text(sharedText)
                else -> null
            }
        }
        else -> null
    }
}

private fun isSupportedUri(uri: String): Boolean {
    val scheme = uri.substringBefore(':', missingDelimiterValue = "").lowercase()
    return scheme == "content" || scheme == "file"
}
