package com.past9.phoneaos.triggers

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.past9.phoneaos.data.DEFAULT_RING_MS
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.system.ChatOnScreen
import com.past9.phoneaos.system.ForegroundGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * The audible part of an `insistent` reminder: loops the tone its sound profile picks on the alarm
 * stream for [ReminderDnd.RING_MS], lifts Total silence to Priority only when the reminder is also
 * urgent and the app has policy access, and puts everything back on every exit path.
 *
 * Its twin is `wakeup/WakeUpService`: that one is the wake path (overlay, watch and paired computer),
 * so a reminder must not borrow it, or every paired device would see a wake.
 */
class ReminderRingService : Service() {
    private var player: MediaPlayer? = null
    private var savedVolume: Int? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var entered = false
    private var scheduledAt = 0L
    private var taskId = 0L
    private val handler = Handler(Looper.getMainLooper())

    private fun begin(intent: Intent?) {
        val id = intent?.getLongExtra(EXTRA_TASK, -1L) ?: -1L
        if (id <= 0) {
            stopSelf()
            return
        }
        val attempt = intent?.getIntExtra(EXTRA_ATTEMPT, 1) ?: 1
        val maxTries = (intent?.getIntExtra(EXTRA_MAX, 1) ?: 1).coerceIn(1, ReminderEscalation.MAX_TRIES_CAP)
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: getString(R.string.svc_reminders_channel)
        val body = intent?.getStringExtra(EXTRA_BODY) ?: ""
        val sound = intent?.getStringExtra(EXTRA_SOUND) ?: ReminderEscalation.SOUND_DEFAULT
        val urgent = intent?.getBooleanExtra(EXTRA_URGENT, false) == true
        val ringAsked = intent?.getIntExtra(EXTRA_RING_MS, DEFAULT_RING_MS) ?: DEFAULT_RING_MS
        scheduledAt = intent?.getLongExtra(EXTRA_AT, 0L) ?: 0L
        taskId = id
        val rule = ReminderEscalation.Rule(ReminderEscalation.INSISTENT, sound, ReminderEscalation.INSISTENT_REPEAT_MIN, maxTries, urgent, ringAsked)

        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        // Share the already-posted agent card notification when present, so ringing never posts a second,
        // legacy-shaped notification for the same occurrence.
        val cardKey = prefs().getString("cardkey_$id", null)
        val nm0 = getSystemService(NotificationManager::class.java)
        val card = if (Build.VERSION.SDK_INT >= 23 && cardKey != null) runCatching {
            nm0?.activeNotifications?.firstOrNull { it.notification.extras.getString("card_key") == cardKey }
        }.getOrNull() else null
        val ok = ForegroundGuard.enter(this, card?.id ?: Reminders.notificationId(id), type) {
            card?.notification ?: Reminders.buildNotification(this, id, title, body, rule, attempt, maxTries, ringing = true)
        }
        if (!ok) return
        entered = true

        // The user is already looking at the app: showing the reminder is enough, so the ring never
        // starts — and that includes the full-screen launch of a locked phone opening it.
        if (ChatOnScreen.resumed) {
            Log.i(TAG, "ring skipped: app on screen task=$id")
            stopSelf()
            return
        }

        val nm = getSystemService(NotificationManager::class.java)
        val filter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
        val access = nm?.isNotificationPolicyAccessGranted == true
        val lift = ReminderDnd.shouldLift(rule, access, filter, liftEnabled())
        if (lift) {
            prefs().edit().putInt(ReminderDnd.PREV_FILTER, filter).commit()
            runCatching { nm?.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY) }
        }
        record(filter)

        val ringMs = ReminderDnd.ringMs(rule).coerceAtMost(ReminderDnd.RING_CAP_MS)
        Log.i(TAG, "ring task=$id filter=$filter access=$access lift=$lift ms=$ringMs sound=$sound")
        startPlayer(sound)
        raiseVolume(sound)
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Agent:reminder-ring")?.apply {
            runCatching { acquire(ReminderDnd.RING_CAP_MS) }
        }
        handler.postDelayed({ stopSelf() }, ringMs)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!entered) begin(intent)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startPlayer(sound: String) {
        stopPlayer()
        // The profile picks the tone: the phone's notification sound by default, its alarm tone when
        // the reminder asked for it. Playback stays on the alarm stream so DND "Alarms only" and the
        // Total-silence lift keep letting it through.
        val uri = Reminders.soundUri(this, sound) ?: return
        player = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                setDataSource(this@ReminderRingService, uri)
                isLooping = true
                prepare(); start()
            }
        }.getOrNull()
    }

    private fun stopPlayer() {
        runCatching { player?.stop(); player?.release() }
        player = null
    }

    /**
     * The alarm stream is raised for the profiles that should carry: `default` and `alarm`. A `soft`
     * ring plays the phone's notification tone at whatever volume the phone is at, which is what
     * makes it the gentle choice.
     *
     * The value found is also written to prefs before the stream moves, so a process killed mid-ring
     * can still be put back by [Reminders.reconcileVolume].
     */
    private fun raiseVolume(sound: String) {
        if (sound == ReminderEscalation.SOUND_SOFT) return
        val am = getSystemService(AudioManager::class.java) ?: return
        val p = prefs()
        if (savedVolume == null) {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val current = am.getStreamVolume(AudioManager.STREAM_ALARM)
            // A record left by a killed ring is the value to go back to only while the stream is still
            // where that ring left it; a volume set since is the user's, not ours to undo.
            savedVolume = p.getInt(ReminderDnd.VOLUME_KEY, -1).takeIf { it >= 0 && current == max } ?: current
        }
        p.edit().putInt(ReminderDnd.VOLUME_KEY, savedVolume!!).commit()
        runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0) }
    }

    /**
     * Only a stream still where this ring left it is put back, the same rule the interruption filter
     * follows in [onDestroy] and [Reminders.reconcileVolume] follows on the next sync: a value the user
     * changed during the ring, or one left in prefs by a killed ring and since replaced, is theirs. The
     * record is dropped either way.
     */
    private fun restoreVolume() {
        val p = prefs()
        val v = savedVolume ?: p.getInt(ReminderDnd.VOLUME_KEY, -1).takeIf { it >= 0 }
        savedVolume = null
        p.edit().remove(ReminderDnd.VOLUME_KEY).commit()
        if (v == null) return
        val am = getSystemService(AudioManager::class.java) ?: return
        runCatching {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            if (am.getStreamVolume(AudioManager.STREAM_ALARM) == max) am.setStreamVolume(AudioManager.STREAM_ALARM, v, 0)
        }
    }

    private fun liftEnabled(): Boolean = App.graph(this)?.settings?.extra(ReminderDnd.LIFT_KEY) != "off"

    private fun prefs() = getSharedPreferences("reminders", Context.MODE_PRIVATE)

    /** The record the Reliability self-test shows: what was asked, what happened, which filter. */
    private fun record(filter: Int) {
        val p = prefs()
        val o = runCatching { JSONObject(p.getString(TEST_KEY, "{}")!!) }.getOrElse { JSONObject() }
        o.put("scheduled", if (scheduledAt > 0) scheduledAt else System.currentTimeMillis())
        o.put("fired", System.currentTimeMillis())
        o.put("filter", filter)
        o.put("bypass", Reminders.bypassReport(this))
        p.edit().putString(TEST_KEY, o.toString()).commit()
    }

    private fun recordAfter() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val p = prefs()
        val o = runCatching { JSONObject(p.getString(TEST_KEY, "{}")!!) }.getOrElse { JSONObject() }
        o.put("filter_after", nm.currentInterruptionFilter)
        p.edit().putString(TEST_KEY, o.toString()).commit()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopPlayer()
        val was = savedVolume
        restoreVolume()
        val nm = getSystemService(NotificationManager::class.java)
        val prev = prefs().getInt(ReminderDnd.PREV_FILTER, -1)
        if (prev != -1) {
            // The user's own change during the ring wins; only a filter we lifted is restored.
            runCatching {
                if (nm?.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY) nm.setInterruptionFilter(prev)
            }
            prefs().edit().remove(ReminderDnd.PREV_FILTER).commit()
        }
        recordAfter()
        runCatching { wakeLock?.release() }
        wakeLock = null
        if (entered) {
            // The ring is over: drop the foreground flag so the reminder is an ordinary, dismissible
            // notification again, then put its plain shape back.
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            ForegroundGuard.left(this)
        }
        Log.i(TAG, "ring end task=$taskId filter=${nm?.currentInterruptionFilter} volume=$was")
        if (taskId > 0) {
            CoroutineScope(Dispatchers.IO).launch { runCatching { Reminders.ringStopped(applicationContext, taskId) } }
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_TASK = "taskId"
        const val EXTRA_ATTEMPT = "attempt"
        const val EXTRA_MAX = "maxTries"
        const val EXTRA_TITLE = "title"
        const val EXTRA_BODY = "body"
        const val EXTRA_SOUND = "sound"
        const val EXTRA_URGENT = "urgent"
        const val EXTRA_AT = "at"
        const val EXTRA_RING_MS = "ring_ms"

        private const val TEST_KEY = "dnd_test"
        private const val TAG = "Reminders"

        /**
         * Start the ring. The reminder notification is already posted by `Reminders.fire`; this
         * service rebuilds the same notification only because `startForeground` needs one of its own.
         */
        fun ring(
            context: Context,
            taskId: Long,
            attempt: Int,
            maxTries: Int,
            title: String = "",
            body: String = "",
            sound: String = ReminderEscalation.SOUND_DEFAULT,
            urgent: Boolean = false,
            at: Long = 0L,
            ringMs: Int = DEFAULT_RING_MS,
        ): Boolean {
            val i = Intent(context, ReminderRingService::class.java)
                .putExtra(EXTRA_TASK, taskId)
                .putExtra(EXTRA_ATTEMPT, attempt)
                .putExtra(EXTRA_MAX, maxTries)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_BODY, body)
                .putExtra(EXTRA_SOUND, sound)
                .putExtra(EXTRA_URGENT, urgent)
                .putExtra(EXTRA_AT, at)
                .putExtra(EXTRA_RING_MS, ringMs.coerceIn(1, ReminderEscalation.RING_CAP))
            // One ring at a time: while the service is up, a second reminder keeps its plain shape and
            // waits for its next attempt, instead of stealing the Stop action of the ring that plays.
            if (ForegroundGuard.isUp(ReminderRingService::class.java)) return false
            return ForegroundGuard.start(context, ReminderRingService::class.java, i)
        }

        fun stop(context: Context) = ForegroundGuard.stop(context, ReminderRingService::class.java)

        fun testRecord(context: Context): JSONObject? = runCatching {
            val s = context.getSharedPreferences("reminders", Context.MODE_PRIVATE).getString(TEST_KEY, null) ?: return null
            JSONObject(s)
        }.getOrNull()
    }
}
