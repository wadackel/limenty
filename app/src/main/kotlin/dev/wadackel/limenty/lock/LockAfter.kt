package dev.wadackel.limenty.lock

/** How long the app may stay in the background before it locks. The phone locking locks it at once. */
enum class LockAfter(val label: String, val millis: Long) {
    Immediately("Immediately", 0),
    OneMinute("1 minute", 60_000),
    FiveMinutes("5 minutes", 5 * 60_000),
    FifteenMinutes("15 minutes", 15 * 60_000),
    OneHour("1 hour", 60 * 60_000),
    ;

    companion object {
        val Default = FiveMinutes

        /** A stored name this build does not know falls back to the default rather than to no lock. */
        fun parse(name: String?): LockAfter = entries.firstOrNull { it.name == name } ?: Default
    }
}
