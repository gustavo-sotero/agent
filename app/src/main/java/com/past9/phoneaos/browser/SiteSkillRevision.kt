package com.past9.phoneaos.browser

import com.past9.phoneaos.connections.LearnedApp
import com.past9.phoneaos.connections.LearnedStore
import com.past9.phoneaos.connections.LearnedTool
import com.past9.phoneaos.connections.WebApps

/**
 * Suggestion-only message shown when a site or a recorded site skill fails. It never edits, saves or deletes any
 * skill: the user or agent must review the draft and go through the normal approval path.
 */
object SiteSkillRevision {
    const val HINT = "If a saved skill or learned site tool for this site broke, review and revise it (skill_read/skill_save or webapp_guide/webapp_save). This is a suggestion only; nothing is changed automatically."

    /** Concise hint for a failed learned site tool; names the tool and matching learned app, never changes them. */
    fun forFailure(app: LearnedApp, tool: LearnedTool): String =
        "The site may have changed: review and revise the saved skill for ${app.name} (${WebApps.toolName(app, tool)}) with webapp_guide and webapp_save. This is a suggestion only; nothing was changed automatically."

    /** Hint for a broken site/browser failure, naming any saved web apps whose host matches when available. */
    fun forSite(url: String, store: LearnedStore? = null): String {
        val site = SiteCatalog.siteOf(url) ?: return HINT
        val matches = store?.apps?.value.orEmpty().filter { !it.isScreen && SiteCatalog.siteOf(it.startUrl) == site }
        if (matches.isEmpty()) return HINT
        val names = matches.joinToString(", ") { app -> app.name.ifBlank { app.id } + " (" + app.tools.joinToString(", ") { it.name } + ")" }
        return "A saved site skill for $site exists: $names. If the site broke, review and revise it (webapp_guide/webapp_save or skill_read/skill_save). This is a suggestion only; nothing is changed automatically."
    }
}
