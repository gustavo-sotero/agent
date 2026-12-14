package com.past9.phoneaos.ui

import android.content.ClipboardManager
import android.net.Uri

/** A picture sitting on the clipboard, with the type the clip or the resolver reported. */
data class ClipboardPicture(val uri: Uri, val mime: String)

/**
 * The picture on the clipboard, or null when it holds something else. It never reads bytes: the URI grant ends with
 * the clipboard, so the caller copies the file at once (the composer's own import does that).
 */
fun clipboardPicture(clipboard: ClipboardManager, typeOf: (Uri) -> String?): ClipboardPicture? {
    val clip = clipboard.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    val item = clip.getItemAt(0)
    val uri = item.uri ?: return null
    val described = clip.description?.getMimeType(0)?.takeIf { it.startsWith("image/") }
    val resolved = if (described == null) {
        runCatching { typeOf(uri) }.getOrNull()?.takeIf { it.startsWith("image/") }
    } else null
    val mime = described ?: resolved ?: return null
    return ClipboardPicture(uri, mime)
}
