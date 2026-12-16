package dev.wadackel.limenty.widget

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import androidx.core.util.SizeFCompat
import androidx.core.widget.RemoteViewsCompat
import dev.wadackel.limenty.MainActivity
import dev.wadackel.limenty.R
import dev.wadackel.limenty.shortcut.EXTRA_HOST_ID
import dev.wadackel.limenty.shortcut.openHostTemplate

/**
 * The widget's three faces, by the smallest size each is drawn for, in dp. A launcher picks the
 * largest one that fits, so a 4x1 widget, wide but one row tall, gets the count. A cell's size
 * varies by launcher and display: on the foldable emulator's Launcher3 one row is 91 to 120 tall
 * and two are 198 to 256, two columns 187 to 253 wide, so the lines sit between those.
 */
enum class WidgetLayout(val minSize: SizeFCompat) {
    /** 2x1: how many hosts are connected and one dot per host; pressing it opens the host list. */
    Count(SizeFCompat(100f, 40f)),

    /** 2x2: each host's name and dot. */
    Narrow(SizeFCompat(100f, 130f)),

    /** 4x2: each host's name, address and `Connected`, with the title in the header. */
    Wide(SizeFCompat(280f, 130f)),
    ;

    companion object {
        fun forSize(size: SizeFCompat): WidgetLayout = entries.first { it.minSize == size }
    }
}

const val ACTION_REFRESH_WIDGETS = "dev.wadackel.limenty.action.REFRESH_WIDGETS"

/** Builds the widget's views; nothing here reads the app's state, so a test can hand it any content. */
object HostWidgetViews {
    fun build(context: Context, appWidgetId: Int, layout: WidgetLayout, content: WidgetContent): RemoteViews = when (layout) {
        WidgetLayout.Count -> count(context, content)
        WidgetLayout.Narrow -> list(context, appWidgetId, content, wide = false)
        WidgetLayout.Wide -> list(context, appWidgetId, content, wide = true)
    }

    private fun list(context: Context, appWidgetId: Int, content: WidgetContent, wide: Boolean): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_hosts)
        views.setViewVisibility(R.id.widget_title, if (wide) View.VISIBLE else View.INVISIBLE)
        views.setOnClickPendingIntent(R.id.widget_refresh, refreshIntent(context))

        val list = if (wide) R.id.widget_list_wide else R.id.widget_list_narrow
        views.setViewVisibility(R.id.widget_list_wide, if (wide) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.widget_list_narrow, if (wide) View.GONE else View.VISIBLE)

        val hosts = (content as? WidgetContent.Hosts)?.hosts.orEmpty()
        val items = RemoteViewsCompat.RemoteCollectionItems.Builder()
            .setViewTypeCount(2)
            .apply { hosts.forEachIndexed { index, host -> addItem(index.toLong(), row(context, host, wide)) } }
            .build()
        RemoteViewsCompat.setRemoteAdapter(context, views, appWidgetId, list, items)
        // A row in a collection cannot carry a PendingIntent of its own; it fills in the host's id.
        views.setPendingIntentTemplate(list, openHostTemplateIntent(context))

        views.setEmptyView(list, R.id.widget_empty)
        views.setTextViewText(R.id.widget_empty, context.getString(emptyText(content)))
        views.setOnClickPendingIntent(R.id.widget_empty, openAppIntent(context))
        return views
    }

    internal fun row(context: Context, host: WidgetHost, wide: Boolean): RemoteViews {
        val layout = when {
            wide && host.connected -> R.layout.widget_row_wide_connected
            wide -> R.layout.widget_row_wide
            host.connected -> R.layout.widget_row_narrow_connected
            else -> R.layout.widget_row_narrow
        }
        return RemoteViews(context.packageName, layout).apply {
            setTextViewText(R.id.widget_row_name, host.name)
            if (wide) setTextViewText(R.id.widget_row_address, host.address)
            setContentDescription(R.id.widget_row, rowDescription(host, wide))
            setOnClickFillInIntent(R.id.widget_row, Intent().putExtra(EXTRA_HOST_ID, host.id))
        }
    }

    private fun count(context: Context, content: WidgetContent): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_count)
        views.removeAllViews(R.id.widget_count_dots)
        val hosts = (content as? WidgetContent.Hosts)?.hosts.orEmpty()
        if (hosts.isEmpty()) {
            views.setViewVisibility(R.id.widget_count_number, View.GONE)
            views.setTextViewText(R.id.widget_count_label, context.getString(emptyText(content, short = true)))
            views.setContentDescription(android.R.id.background, context.getString(emptyText(content)))
        } else {
            val connected = hosts.count { it.connected }
            views.setViewVisibility(R.id.widget_count_number, View.VISIBLE)
            views.setTextViewText(R.id.widget_count_number, connected.toString())
            views.setTextViewText(R.id.widget_count_label, context.getString(R.string.widget_count_label))
            // Connected first and from the start: these dots name no host, and when more hosts than
            // fit are saved, the ones cut off at the end are then hosts that are not connected.
            hosts.sortedByDescending { it.connected }.forEach { host ->
                val dot = if (host.connected) R.layout.widget_count_dot_on else R.layout.widget_count_dot_off
                views.addView(R.id.widget_count_dots, RemoteViews(context.packageName, dot))
            }
            views.setContentDescription(android.R.id.background, "$connected of ${hosts.size} hosts connected")
        }
        views.setOnClickPendingIntent(android.R.id.background, openAppIntent(context))
        return views
    }

    private fun emptyText(content: WidgetContent, short: Boolean = false): Int = when {
        content is WidgetContent.Unreadable && short -> R.string.widget_unreadable_short
        content is WidgetContent.Unreadable -> R.string.widget_unreadable
        short -> R.string.widget_no_hosts_short
        else -> R.string.widget_no_hosts
    }

    /** What a screen reader says of a row, where the 2x2 row has no word for its state. */
    internal fun rowDescription(host: WidgetHost, wide: Boolean): String = buildList {
        add(host.name)
        if (wide) add(host.address)
        add(if (host.connected) "connected" else "not connected")
    }.joinToString(", ")

    /**
     * Mutable because each row fills in its host's id. A fill-in cannot replace the component or the
     * action set here, and of what it can add `MainActivity` reads only the host id, so the most the
     * launcher holding it can change is which saved host opens (docs/security.md, "Home-screen widget").
     */
    private fun openHostTemplateIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_OPEN_HOST,
        openHostTemplate(context),
        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * Opens the host list. Starting the task over is what gets there from a terminal left open: the
     * launcher icon's intent would bring that terminal back instead. Sessions live in the container,
     * so nothing connected is lost with the old screen.
     */
    private fun openAppIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_OPEN_APP,
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun refreshIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_REFRESH,
        Intent(ACTION_REFRESH_WIDGETS).setComponent(ComponentName(context, HostWidgetProvider::class.java)),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private const val REQUEST_OPEN_HOST = 1
    private const val REQUEST_OPEN_APP = 2
    private const val REQUEST_REFRESH = 3
}
