package com.past9.phoneaos.plan

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.habits.HabitPlan
import com.past9.phoneaos.triggers.Overnight
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Loads the deterministic resume strip from today's real data; never blocks composition, no model call. */
object ResumeLoader {
    suspend fun load(context: Context, dataDb: AppDb, now: Long = System.currentTimeMillis()): ResumeStrip? {
        val g = App.graph(context)
        val settings = g.settings
        if (!settings.uxHelpers()) return null
        val chat = dataDb.chat()
        val last = runCatching { chat.latestUserItem() }.getOrNull() ?: return null
        if (settings.resumeSeenUserId() == last.id) return null
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val local = g.db
        val endOfToday = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val tasks = local.tasks().openTasks()
            .filter { it.dueAt != null && it.dueAt!! < endOfToday && (it.status == "todo" || it.status == "doing") }
            .map { ResumeTask(it.id, it.title, it.dueAt!! < now, it.dueAt!!) }
        val prefs = context.getSharedPreferences("habits", Context.MODE_PRIVATE)
        val habits = local.habits().active().mapNotNull { h ->
            val mark = local.habits().checkins(h.id, today.toString()).firstOrNull { it.date == today.toString() }
            val silenced = prefs.getString("silenced_date_${h.id}", null) == today.toString()
            val done = mark?.state == HabitPlan.DONE || mark?.state == HabitPlan.PAUSED || mark?.state == HabitPlan.NOT_APPLICABLE
            if (silenced || done || !HabitPlan.applies(h, today)) null else ResumeHabit(h.id, h.title)
        }
        val card = runCatching { chat.latestMorningCard() }.getOrNull()
        val cardMeta = card?.let { runCatching { JSONObject(it.meta) }.getOrNull() }
        var ideas = if (cardMeta != null && cardMeta.optString("key") == "morning:$today") {
            cardMeta.optJSONArray("ideas")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }.orEmpty()
        } else emptyList()
        if (ideas.isEmpty()) Overnight.brief.value?.ideas?.map { it.text }?.filter { it.isNotBlank() }?.let { if (it.isNotEmpty()) ideas = it }
        val plan = runCatching { local.plans().plan(today.toString()) }.getOrNull()
        if (ideas.isEmpty() && plan != null) {
            ideas = runCatching { com.past9.phoneaos.tools.PlanTools.decode(plan.json).map { it.title }.filter { it.isNotBlank() }.take(3) }.getOrDefault(emptyList())
        }
        val hasLists = runCatching { local.listDao().lists().first().isNotEmpty() }.getOrDefault(false)
        val input = ResumeInput(
            lastUserId = last.id, lastUserAt = last.createdAt, today = today, now = now, zone = zone,
            tasks = tasks, habits = habits, morningIdeas = ideas,
            dayPlan = plan?.let { ResumePlan(it.date) }, hasLists = hasLists, seenUserId = settings.resumeSeenUserId(),
        )
        return ResumePlanner.plan(input)
    }
}
