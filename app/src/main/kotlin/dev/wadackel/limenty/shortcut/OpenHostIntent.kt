package dev.wadackel.limenty.shortcut

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * What a home-screen shortcut or a widget row sends to open a host: a custom action, the host's id
 * and nothing else.
 *
 * It targets [OPEN_HOST_ALIAS], an `<activity-alias>` that is not exported, so only the system
 * starting a shortcut the app itself published, or a `PendingIntent` the app made, can reach it.
 * `MainActivity` is exported for the launcher, and an explicit intent to it ignores intent filters,
 * so the action alone proves nothing: [readOpenHost] insists on the alias.
 */
const val ACTION_OPEN_HOST = "dev.wadackel.limenty.action.OPEN_HOST"
const val EXTRA_HOST_ID = "dev.wadackel.limenty.extra.HOST_ID"

// The class name, not the package: the debug build's package carries a suffix the class names do not.
const val OPEN_HOST_ALIAS = "dev.wadackel.limenty.OpenHost"

fun openHostIntent(context: Context, hostId: String): Intent = openHostTemplate(context).putExtra(EXTRA_HOST_ID, hostId)

/** The intent without its host, for the widget, whose rows each fill in their own. */
fun openHostTemplate(context: Context): Intent = Intent(ACTION_OPEN_HOST)
    .setComponent(ComponentName(context.packageName, OPEN_HOST_ALIAS))

/** Why an intent that asked to open a host was not acted on. */
enum class IgnoredOpen(val logName: String) {
    /** Sent to `MainActivity` itself, which any app can do, rather than through the alias. */
    Foreign("foreign"),

    /** Recents re-delivers the intent a task was started with after its process died. */
    History("history"),

    /** The activity was restored with the intent it was first created from. */
    Recreated("recreated"),
}

sealed interface OpenHostIntent {
    /** Not a request to open a host: the launcher icon, a notification, anything else. */
    data object NotARequest : OpenHostIntent

    data class Open(val hostId: String) : OpenHostIntent

    data class Ignored(val reason: IgnoredOpen) : OpenHostIntent
}

/**
 * Reads an intent's fields, kept apart from [Intent] so the rules can be tested without one.
 *
 * [freshStart] is false for an activity restored from saved state, which still holds the intent it
 * was created from: acting on it again would connect with nobody having asked.
 */
fun readOpenHost(
    action: String?,
    componentClassName: String?,
    hostId: String?,
    flags: Int,
    freshStart: Boolean,
): OpenHostIntent {
    if (action != ACTION_OPEN_HOST) return OpenHostIntent.NotARequest
    if (componentClassName != OPEN_HOST_ALIAS) return OpenHostIntent.Ignored(IgnoredOpen.Foreign)
    if (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return OpenHostIntent.Ignored(IgnoredOpen.History)
    if (!freshStart) return OpenHostIntent.Ignored(IgnoredOpen.Recreated)
    if (hostId.isNullOrBlank()) return OpenHostIntent.NotARequest
    return OpenHostIntent.Open(hostId)
}

/**
 * The extra is read only from an intent that came through the alias. [Intent.getStringExtra] unparcels
 * the whole bundle, and a foreign sender's bundle may hold a class this app does not have, which
 * throws in this process: the exported activity would crash on an intent it was going to ignore.
 */
fun Intent.toOpenHost(freshStart: Boolean): OpenHostIntent {
    val ours = action == ACTION_OPEN_HOST && component?.className == OPEN_HOST_ALIAS
    val hostId = if (ours) runCatching { getStringExtra(EXTRA_HOST_ID) }.getOrNull() else null
    return readOpenHost(action, component?.className, hostId, flags, freshStart)
}

/**
 * One tap on a shortcut or a widget row. The [token] makes two taps on the same host two requests: a state holder
 * compares values, and would otherwise swallow the second.
 */
data class OpenHostRequest(val hostId: String, val token: Long)
