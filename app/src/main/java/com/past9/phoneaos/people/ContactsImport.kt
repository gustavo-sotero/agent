package com.past9.phoneaos.people

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

/**
 * Importing the phone's contacts (GitHub issue #13, made opt-in on purpose): the permission is in the manifest, and it
 * is asked for only at the moment the person taps Import on the People screen, never at app start. Only names are
 * read, nothing else, and only names that are not already on the list are added.
 */
object ContactsImport {
    /** How many names one import can add; the screen says so when the cap is reached. */
    const val MAX = 500

    fun allowed(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** Every distinct contact name on the phone, sorted. Empty when the permission has not been given. */
    fun names(context: Context): List<String> = if (!allowed(context)) emptyList() else runCatching { query(context) }.getOrDefault(emptyList())

    /** The provider read itself; a provider that throws is a failure, not "nobody new". */
    private fun query(context: Context): List<String> {
        val out = LinkedHashSet<String>()
        context.contentResolver.query(ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY), null, null,
            ContactsContract.Contacts.DISPLAY_NAME_PRIMARY + " ASC")?.use { c ->
            while (c.moveToNext()) {
                val n = c.getString(0)?.trim().orEmpty()
                if (n.isNotEmpty()) out += n
            }
        }
        return out.toList()
    }

    /** Add the names not on the list yet, at most [MAX]. Denial and a provider failure are their own results. */
    suspend fun into(context: Context, repo: PeopleRepository, read: (Context) -> List<String> = { query(it) }): ContactsImportResult {
        if (!allowed(context)) return ContactsImportResult.Denied
        val found = runCatching { read(context) }.getOrElse { return ContactsImportResult.Failed }
        val have = repo.people().map { it.name.trim().lowercase() }.toSet()
        var added = 0
        for (name in found.filter { it.lowercase() !in have }.take(MAX)) {
            if (runCatching { repo.add(name) }.isSuccess) added++
        }
        return ContactsImportResult.Added(added)
    }
}
