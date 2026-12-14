package com.past9.phoneaos.capture

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.past9.phoneaos.MainActivity
import com.past9.phoneaos.R

/**
 * One button that opens the capture sheet. A RemoteViews host cannot hold a usable text field, so the widget
 * only asks the app for the sheet; nothing is captured until the person presses Add there.
 */
class CaptureWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { manager.updateAppWidget(it, views(context)) }
    }

    companion object {
        fun views(context: Context): RemoteViews =
            RemoteViews(context.packageName, R.layout.capture_widget).apply {
                setOnClickPendingIntent(R.id.capture_button, intent(context))
            }

        fun intent(context: Context): PendingIntent = PendingIntent.getActivity(
            context,
            1,
            request(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /** What the tap asks for: the app itself, on its capture action. */
        fun request(context: Context): Intent = Intent(context, MainActivity::class.java).setAction(ACTION_CAPTURE)

        /** The launchers that hold the widget, so a settings change can refresh them without waking anything. */
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, CaptureWidgetProvider::class.java))
            ids.forEach { manager.updateAppWidget(it, views(context)) }
        }
    }
}
