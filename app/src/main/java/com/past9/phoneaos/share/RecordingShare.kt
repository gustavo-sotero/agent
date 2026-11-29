package com.past9.phoneaos.share

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.past9.phoneaos.voice.SavedDictation

/**
 * The share intent for one saved recording: only its WAV, through the app's FileProvider, with read permission for the
 * app the person picks. No raw filesDir path and no other recording goes into the chooser.
 */
fun recordingShareIntent(context: Context, dictation: SavedDictation): Intent {
    val audio = dictation.audio ?: throw java.io.IOException("That recording has no audio.")
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", audio)
    return recordingShareIntent(dictation, uri)
}

/** The same intent once the provider's read URI is known: one WAV, read permission, a chooser subject. */
internal fun recordingShareIntent(dictation: SavedDictation, uri: android.net.Uri): Intent {
    val title = dictation.name.ifBlank { "Recording" }
    return Intent(Intent.ACTION_SEND).setType("audio/wav")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, title)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .also { send -> send.clipData = android.content.ClipData.newRawUri(title, uri) }
}
