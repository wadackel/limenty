package dev.wadackel.limenty.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.core.widget.updateAppWidget
import dev.wadackel.limenty.core.common.log.LogTags
import dev.wadackel.limenty.core.common.log.TermLog
import dev.wadackel.limenty.core.session.SessionId
import dev.wadackel.limenty.core.session.TerminalSession
import dev.wadackel.limenty.core.transport.ConnectionState
import dev.wadackel.limenty.data.HostProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The calls [HostWidgets] makes on the system, apart so a test can see what each widget was given. */
interface WidgetPlatform {
    /** The widgets the owner has placed; none is the usual case, and then nothing is drawn. */
    fun ids(): IntArray

    fun show(id: Int, content: WidgetContent)
}

/** The platform's own [AppWidgetManager], drawing each widget at every size it can be given. */
class SystemWidgets(private val context: Context) : WidgetPlatform {
    private val manager: AppWidgetManager? = AppWidgetManager.getInstance(context)

    override fun ids(): IntArray = manager?.getAppWidgetIds(ComponentName(context, HostWidgetProvider::class.java)) ?: IntArray(0)

    override fun show(id: Int, content: WidgetContent) {
        val manager = manager ?: return
        // Android 12 picks among these itself as the widget is resized; before it, the compat
        // library picks one from the size the launcher last reported.
        manager.updateAppWidget(id, WidgetLayout.entries.map { it.minSize }) { size ->
            HostWidgetViews.build(context, id, WidgetLayout.forSize(size), content)
        }
    }
}

/**
 * Keeps the home-screen widgets in step with the hosts and their connections.
 *
 * Like the shortcuts, it watches the app's own state instead of being told by what changes it, so
 * a connection, a disconnection, an edit or a deletion reaches the widget from wherever it came.
 * While the process lives that is immediate. Once it is gone nothing is left to say that a session
 * ended, and the widget keeps what it last showed until the system's periodic update, the refresh
 * button or the next start of the app runs this again, each of which starts with no sessions.
 */
class HostWidgets(
    private val platform: WidgetPlatform,
    hosts: StateFlow<List<HostProfile>?>,
    loadFailed: StateFlow<Boolean>,
    sessions: StateFlow<List<TerminalSession>>,
    sessionStates: StateFlow<Map<SessionId, ConnectionState>>,
    private val scope: CoroutineScope,
    // Every call is an IPC to the system, which strict mode flags on the main thread.
    private val callDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val log = TermLog.logger(LogTags.WIDGET)

    // Nothing until the host file has been read: an empty list before that would draw "no hosts"
    // over hosts that are about to appear.
    private val content: Flow<WidgetContent> =
        combine(hosts.filterNotNull(), loadFailed, sessions, sessionStates, ::widgetContent).distinctUntilChanged()

    fun start() {
        scope.launch { content.collect { show(it, platform.ids(), reason = "change") } }
    }

    /**
     * Draws [ids] (every widget when null) from the state as it is now, once the hosts are known.
     * For the system's update, a resize and the refresh button: the content may not have changed,
     * and the watch above draws only when it does.
     */
    suspend fun refresh(ids: IntArray?, reason: String) {
        show(content.first(), ids ?: platform.ids(), reason)
    }

    private suspend fun show(content: WidgetContent, ids: IntArray, reason: String) {
        if (ids.isEmpty()) return
        try {
            withContext(callDispatcher) { ids.forEach { platform.show(it, content) } }
            val hosts = (content as? WidgetContent.Hosts)?.hosts
            log.i(
                "widget.updated",
                "reason" to reason,
                "widgets" to ids.size,
                "hosts" to (hosts?.size?.toString() ?: "unreadable"),
                "connected" to (hosts?.count { it.connected } ?: 0),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // A widget removed between listing and drawing, or a system refusing the call, is no
            // reason to take down the collector that keeps every other widget current.
            log.w(failure, "widget.updateFailed", "reason" to reason)
        }
    }
}
