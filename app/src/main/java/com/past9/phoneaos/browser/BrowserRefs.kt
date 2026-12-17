package com.past9.phoneaos.browser

/** One ref captured in a snapshot: what the agent saw before it acts. */
data class SnapshotRef(val ref: String, val role: String = "", val name: String = "", val tag: String = "", val text: String = "")

sealed interface RefValidation {
    data object Ok : RefValidation
    data class Stale(val reason: String, val expected: SnapshotRef?, val actual: SnapshotRef?) : RefValidation
}

/**
 * Snapshot ref register keyed by engine tab and URL. A ref is valid only while the page is still on the URL where
 * the snapshot was taken and the live element still has the same tag/role/name/text. Anything else is `stale_ref`.
 */
class RefStore {
    private data class Key(val tab: String, val url: String)
    private val refs = HashMap<Key, LinkedHashMap<String, SnapshotRef>>()

    @Synchronized fun update(tab: String, url: String, list: List<SnapshotRef>) {
        val map = LinkedHashMap<String, SnapshotRef>()
        list.forEach { map[it.ref] = it }
        refs[Key(tab, url)] = map
    }

    @Synchronized fun snapshot(tab: String, url: String): List<SnapshotRef> = refs[Key(tab, url)]?.values?.toList().orEmpty()

    @Synchronized fun get(tab: String, url: String, ref: String): SnapshotRef? = refs[Key(tab, url)]?.get(ref)

    @Synchronized fun validate(tab: String, url: String, ref: String, actual: SnapshotRef?): RefValidation {
        val expected = refs[Key(tab, url)]?.get(ref)
            ?: return RefValidation.Stale("Ref $ref was not in the last snapshot for this page; read a fresh snapshot and retry.", null, actual)
        if (actual == null) return RefValidation.Stale("Ref $ref is no longer on the page; it changed since the snapshot.", expected, null)
        val same = expected.ref == actual.ref && expected.role == actual.role && expected.name == actual.name &&
            expected.tag == actual.tag && expected.text == actual.text
        return if (same) RefValidation.Ok else RefValidation.Stale("Ref $ref changed since the snapshot.", expected, actual)
    }

    @Synchronized fun clear(tab: String) {
        val it = refs.keys.iterator()
        while (it.hasNext()) if (it.next().tab == tab) it.remove()
    }

    @Synchronized fun clearAll() = refs.clear()
}
