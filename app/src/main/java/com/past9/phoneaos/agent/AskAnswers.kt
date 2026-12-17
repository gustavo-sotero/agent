package com.past9.phoneaos.agent

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** Structured ask-user form field kinds (P2.4): plain text, a secret that is never echoed, or an ISO date. */
enum class AskFieldType(val wire: String) {
    TEXT("text"), SECRET("secret"), DATE("date");

    companion object {
        fun fromWire(raw: String?): AskFieldType = entries.firstOrNull { it.wire.equals(raw?.trim(), true) } ?: TEXT
    }
}

data class AskField(
    val name: String,
    val label: String,
    val type: AskFieldType = AskFieldType.TEXT,
    val required: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().put("name", name).put("label", label).put("type", type.wire).put("required", required)

    companion object {
        fun fromJson(o: JSONObject): AskField? {
            val name = o.optString("name").trim().takeIf { it.isNotEmpty() } ?: return null
            val label = o.optString("label").trim().ifEmpty { name }
            return AskField(name, label, AskFieldType.fromWire(o.optString("type")), o.optBoolean("required", true))
        }
    }
}

/** What the user chose on a question card: option labels in the order chosen plus optional custom "Other" text. */
data class QuestionAnswer(
    val selected: List<String> = emptyList(),
    val customText: String? = null,
    /** Values typed into structured fields, keyed by field name. Secrets are dropped before anything is stored. */
    val fieldValues: Map<String, String> = emptyMap(),
)

/** The question card's persisted/additive meta shape; old rows without flags stay single-choice, no custom. */
data class AskQuestion(
    val options: List<String>,
    val multiple: Boolean = false,
    val allowCustom: Boolean = false,
    val answer: String? = null,
    val answers: List<String> = emptyList(),
    val custom: String? = null,
    val fields: List<AskField> = emptyList(),
    /** Non-secret field values persisted for showing an answered card; secret fields are never stored here. */
    val fieldValues: Map<String, String> = emptyMap(),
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
            val fields = meta.optJSONArray("fields")?.let { a ->
                (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { AskField.fromJson(it) } }
            }.orEmpty()
            val values = meta.optJSONObject("fieldValues")?.let { o ->
                o.keys().asSequence().associateWith { k -> o.optString(k) }
            }.orEmpty()
            return AskQuestion(
                options = opts,
                multiple = meta.optBoolean("multiple", false),
                allowCustom = meta.optBoolean("allowCustom", false),
                answer = meta.optString("answer").takeIf { it.isNotBlank() },
                answers = answers,
                custom = meta.optString("custom").takeIf { it.isNotBlank() },
                fields = fields,
                fieldValues = values,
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
    const val SECRET_PLACEHOLDER = "[hidden]"
    const val DATE_ERROR = "Use a date like YYYY-MM-DD."
    private val DATE = Regex("^\\d{4}-\\d{2}-\\d{2}$")

    private fun refusalSelected(q: AskQuestion, selected: List<String>) = selected.any { AskOptions.refuses(it) }

    private fun fieldValue(q: AskQuestion, answer: QuestionAnswer, name: String): String =
        answer.fieldValues[name].orEmpty().trim()

    private fun validDate(raw: String): Boolean =
        DATE.matches(raw) && runCatching { LocalDate.parse(raw) }.isSuccess

    /** Returns a user-facing reason when [answer] is not valid for [q], or null when valid. */
    fun validate(q: AskQuestion, answer: QuestionAnswer): String? {
        if (q.fields.isNotEmpty()) {
            val known = q.fields.map { it.name }.toSet()
            val unknownFields = answer.fieldValues.keys.filter { it !in known }
            if (unknownFields.isNotEmpty()) return "Unknown field: ${unknownFields.joinToString()}"
            for (f in q.fields) {
                val value = fieldValue(q, answer, f.name)
                if (f.required && value.isEmpty()) return "Fill in ${f.label}."
                if (value.isNotEmpty() && f.type == AskFieldType.DATE && !validDate(value)) return DATE_ERROR
            }
            // A pure form card has no option buttons to choose.
            if (q.options.isEmpty()) return null
            // Forms that also carry buttons keep the normal option rules only when the user picked something.
            if (answer.selected.isEmpty() && answer.customText == null) return null
        }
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

    private fun formatField(f: AskField, value: String): String = when (f.type) {
        AskFieldType.SECRET -> "${f.label}: $SECRET_PLACEHOLDER"
        else -> "${f.label}: $value"
    }

    /** The human-readable string stored in meta.answer and returned to the model. */
    fun format(q: AskQuestion, answer: QuestionAnswer, otherLabel: String = OTHER_LABEL): String {
        if (q.fields.isNotEmpty()) {
            val parts = q.fields.mapNotNull { f ->
                val value = fieldValue(q, answer, f.name)
                if (value.isEmpty() && f.type != AskFieldType.SECRET) null else formatField(f, value)
            }.toMutableList()
            if (q.options.isNotEmpty()) {
                val selected = orderedSelected(q, answer.selected)
                val custom = answer.customText?.trim().orEmpty()
                if (selected.isNotEmpty() || custom.isNotEmpty()) {
                    if (!q.multiple) parts += (if (custom.isNotEmpty()) "$otherLabel: $custom" else selected.firstOrNull().orEmpty())
                    else parts += (selected + listOfNotNull(custom.takeIf { it.isNotEmpty() }?.let { "$otherLabel: $it" })).joinToString(", ")
                }
            }
            return parts.joinToString("; ")
        }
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

    /** Writes the compatible meta fields in place and returns the model-facing answer string. Secrets never enter meta. */
    fun write(meta: JSONObject, q: AskQuestion, answer: QuestionAnswer, otherLabel: String = OTHER_LABEL): String {
        val model = format(q, answer, otherLabel)
        val selected = orderedSelected(q, answer.selected)
        val custom = answer.customText?.trim().takeIf { !it.isNullOrEmpty() }
        val structured = if (q.multiple) selected + listOfNotNull(custom?.let { "$otherLabel: $it" }) else emptyList()
        meta.put("answer", model)
        if (q.multiple) meta.put("answers", JSONArray(structured)) else meta.remove("answers")
        if (custom != null) meta.put("custom", custom) else meta.remove("custom")
        if (q.fields.isNotEmpty()) {
            meta.put("fields", JSONArray().apply { q.fields.forEach { put(it.toJson()) } })
            val safe = JSONObject()
            q.fields.filter { it.type != AskFieldType.SECRET }.forEach { f ->
                val value = fieldValue(q, answer, f.name)
                if (value.isNotEmpty()) safe.put(f.name, value)
            }
            if (safe.length() > 0) meta.put("fieldValues", safe) else meta.remove("fieldValues")
        }
        return model
    }

    /** Selected labels for display of an answered row: structured answers when present, else the legacy string. */
    fun displaySelection(q: AskQuestion): Set<String> = when {
        q.answers.isNotEmpty() -> q.answers.toSet()
        q.answer != null && q.options.any { it == q.answer } -> setOf(q.answer)
        else -> emptySet()
    }
}
