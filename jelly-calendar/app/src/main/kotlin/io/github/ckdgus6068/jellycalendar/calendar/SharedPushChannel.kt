package io.github.ckdgus6068.jellycalendar.calendar

/**
 * The shared page as [CalendarSyncer] reaches it to put things up in a shared calendar. The screen
 * that holds the page sets it while it is there; the page answers through
 * [CalendarSyncer.onSharedPush].
 */
interface SharedPushChannel {
    /** The page has loaded (it may still be signing in or opening the calendars). */
    val loaded: Boolean

    /** Hands [request] to the page's `jellyHost.pushShared` (any thread). */
    fun send(request: String)
}
