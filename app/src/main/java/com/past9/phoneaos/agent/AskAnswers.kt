package com.past9.phoneaos.agent

import org.json.JSONArray
import org.json.JSONObject

/** What the user chose on a question card: option labels in the order chosen plus optional custom "Other" text. */
data class QuestionAnswer(val selected: List<String> = emptyList(), val customText: String? = null)

/** The question card's persisted/additive meta shape; old rows without flags stay single-choice, no custom. */
data class AskQuestion(
    val options: List<String>,
    val multiple: Boolean = false,
    val allowCustom: Boolean = false,
    val answer: String? = null,
    val answers: List<String> = emptyList(),
    val custom: String? = null,
) {
    val answered: Boolean get() = !answer.isNullOrBlank()

    companion object {
        fun from(meta: JSONObject): AskQuestion {
            val opts = meta.optJSONArray("options")?.let { a ->
                (0 until a.length()).mapNotNull { i -> a.optString(i).takeIf { it.isNotBlank() } }
            }.orEmpty()
            val answers = meta.optJSONArray("answers")?.let { a ->
                (0 until a.length()).mapNotNull { i -> a.optString(i).takeIf { it.isNotBlank() } }
            }.orEmpty()
            return AskQuestion(
                options = opts,
                multiple = meta.optBoolean("multiple", false),
                allowCustom = meta.optBoolean("allowCustom", false),
                answer = meta.optString("answer").takeIf { it.isNotBlank() },
                answers = answers,
                custom = meta.optString("custom").takeIf { it.isNotBlank() },
            )
        }
    }
}

/** Result of submitting a question answer: only Accepted means the deferred reached the agent. */
sealed interface AnswerOutcome {
    data class Accepted(val model: String) : AnswerOutcome
    data object Conflict : AnswerOutcome
    data class Invalid(val message: String) : AnswerOutcome
    data class WriteFailed(val message: String) : AnswerOutcome
}

/** Pure validation, formatting and meta writing shared by the runtime, the card and external surfaces. */
object AskAnswers {
    const val OTHER_LABEL = "Other"

    private fun refusalSelected(q: AskQuestion, selected: List<String>) = selected.any { AskOptions.refuses(it) }

    /** Returns a user-facing reason when [answer] is not valid for [q], or null when valid. */
    fun validate(q: AskQuestion, answer: QuestionAnswer): String? {
        val selected = answer.selected
        if (selected.size != selected.distinct().size) return "An option was selected more than once."
        val unknown = selected.filter { it !in q.options }
        if (unknown.isNotEmpty()) return "Not an option on this card: ${unknown.joinToString()}"
        val custom = answer.customText?.trim().orEmpty()
        if (answer.customText != null && custom.isEmpty() && q.allowCustom) return "Type an answer for Other."
        if (custom.isNotEmpty() && !q.allowCustom) return "Custom answers are not allowed on this card."
        if (custom.isNotEmpty() && refusalSelected(q, selected)) return "No cannot be combined with another answer."
        if (!q.multiple) {
            if (selected.size + (if (custom.isNotEmpty()) 1 else 0) != 1) return "Choose one option."
        } else {
            if (refusalSelected(q, selected) && (selected.size > 1 || custom.isNotEmpty())) return "No cannot be combined with another answer."
            if (selected.isEmpty() && custom.isEmpty()) return "Choose at least one option or type Other."
        }
        return null
    }

    private fun orderedSelected(q: AskQuestion, selected: List<String>): List<String> =
        // Legacy rows without an options array still carry the caller's single answer.
        if (q.options.isEmpty()) selected.distinct() else q.options.filter { it in selected }

    /** True when [option] is one of the card's offered string options (watch/notification/remote validation). */
    fun matchesOption(question: AskQuestion, option: String): Boolean = question.options.any { it == option }

    /** The human-readable string stored in meta.answer and returned to the model. */
    fun format(q: AskQuestion, answer: QuestionAnswer, otherLabel: String = OTHER_LABEL): String {
        val selected = orderedSelected(q, answer.selected)
        val custom = answer.customText?.trim().orEmpty()
        if (!q.multiple) {
            if (custom.isNotEmpty()) return "$otherLabel: $custom"
            return selected.firstOrNull().orEmpty()
        }
        val parts = selected.toMutableList()
        if (custom.isNotEmpty()) parts += "$otherLabel: $custom"
        return parts.joinToString(", ")
    }

    /** Writes the compatible meta fields in place and returns the model-facing answer string. */
    fun write(meta: JSONObject, q: AskQuestion, answer: QuestionAnswer, otherLabel: String = OTHER_LABEL): String {
        val model = format(q, answer, otherLabel)
        val selected = orderedSelected(q, answer.selected)
        val custom = answer.customText?.trim().takeIf { !it.isNullOrEmpty() }
        val structured = if (q.multiple) selected + listOfNotNull(custom?.let { "$otherLabel: $it" }) else emptyList()
        meta.put("answer", model)
        if (q.multiple) meta.put("answers", JSONArray(structured)) else meta.remove("answers")
        if (custom != null) meta.put("custom", custom) else meta.remove("custom")
        return model
    }

    /** Selected labels for display of an answered row: structured answers when present, else the legacy string. */
    fun displaySelection(q: AskQuestion): Set<String> = when {
        q.answers.isNotEmpty() -> q.answers.toSet()
        q.answer != null && q.options.any { it == q.answer } -> setOf(q.answer)
        else -> emptySet()
    }
}
