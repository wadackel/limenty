package dev.wadackel.limenty.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import dev.wadackel.limenty.LimentyApplication
import dev.wadackel.limenty.core.common.log.LogTags
import dev.wadackel.limenty.core.common.log.TermLog
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What the system calls for the home-screen widget. It only asks [HostWidgets] to draw: the state
 * lives in the app, and the system's own calls (a widget placed, resized, or the periodic update)
 * and the refresh button all come down to drawing that state again.
 *
 * A call here may be what starts the process, and a fresh process has no sessions, which is how
 * the refresh button and the periodic update correct a host left showing as connected.
 */
class HostWidgetProvider : AppWidgetProvider() {
    private val log = TermLog.logger(LogTags.WIDGET)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_REFRESH_WIDGETS) {
            draw(context, ids = null, reason = "refresh")
            return
        }
        super.onReceive(context, intent)
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        draw(context, appWidgetIds, reason = "system")
    }

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        // The cells' size in dp differs by launcher and display, and is what picks the face.
        log.i(
            "widget.resized",
            "minWidth" to newOptions.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH),
            "maxWidth" to newOptions.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH),
            "minHeight" to newOptions.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT),
            "maxHeight" to newOptions.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT),
        )
        draw(context, intArrayOf(appWidgetId), reason = "resized")
    }

    // The host file is read off the main thread, so the receiver keeps the process alive until the
    // drawing is done rather than returning before it starts.
    private fun draw(context: Context, ids: IntArray?, reason: String) {
        val container = (context.applicationContext as LimentyApplication).container
        val pending = goAsync()
        container.scope.launch {
            try {
                withTimeoutOrNull(DRAW_TIMEOUT_MILLIS) { container.widgets.refresh(ids, reason) }
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        // A receiver that has not finished within ten seconds is reported as not responding.
        const val DRAW_TIMEOUT_MILLIS = 8_000L
    }
}
