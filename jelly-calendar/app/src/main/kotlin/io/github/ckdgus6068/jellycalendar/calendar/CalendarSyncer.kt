package io.github.ckdgus6068.jellycalendar.calendar

import android.content.Context
import android.database.ContentObserver
import android.os.SystemClock
import io.github.ckdgus6068.jellycalendar.core.CalendarChoice
import io.github.ckdgus6068.jellycalendar.core.CalendarMirror
import io.github.ckdgus6068.jellycalendar.core.CopyDraft
import io.github.ckdgus6068.jellycalendar.core.EventCalendar
import io.github.ckdgus6068.jellycalendar.core.EventDraft
import io.github.ckdgus6068.jellycalendar.core.JellyStore
import io.github.ckdgus6068.jellycalendar.core.SharedCopyCalendar
import io.github.ckdgus6068.jellycalendar.core.SharedItem
import io.github.ckdgus6068.jellycalendar.core.SharedMirror
import io.github.ckdgus6068.jellycalendar.core.SyncResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * When to mirror the jellies with the picked calendar ([CalendarMirror] does the how): a while
 * after the jellies change, a while after the calendar changes (Google's sync bringing someone's
 * edit down), and whenever the app comes to the front. One sync at a time; a request during a sync
 * runs one more right after it, so no change is left waiting for the next occasion.
 *
 * With [io.github.ckdgus6068.jellycalendar.core.CalendarSyncState.mirrorShared] on, each round
 * also brings the read-only copies of the shared jellies in line ([SharedMirror]), from the list
 * the shared page last handed over. That list is kept in memory only.
 */
@OptIn(FlowPreview::class)
class CalendarSyncer(
    context: Context,
    private val store: JellyStore,
    private val scope: CoroutineScope,
) {
    val gateway = CalendarGateway(context)

    private val running = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = running.asStateFlow()

    private val lock = Mutex()

    @Volatile
    private var again = false

    /** Until then (elapsed realtime), the calendar's notices are the echo of the app's own writes. */
    @Volatile
    private var quietUntil = 0L
    private var observer: ContentObserver? = null
    private val calendarChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * The shared jellies the shared page shows, as it last handed them over; null until it has in
     * this run of the app (nothing is then done to the copies). Never written anywhere.
     */
    @Volatile
    private var sharedItems: List<SharedItem>? = null

    /** The gateway, noting each write so that its echo does not start another sync. */
    private val quiet = object : EventCalendar by gateway, SharedCopyCalendar by gateway {
        override fun insert(calendarId: Long, draft: EventDraft): Long? = wrote { gateway.insert(calendarId, draft) }
        override fun update(calendarId: Long, eventId: Long, draft: EventDraft): Boolean =
            wrote { gateway.update(calendarId, eventId, draft) }
        override fun delete(calendarId: Long, eventId: Long): Boolean = wrote { gateway.delete(calendarId, eventId) }
        override fun insertCopy(calendarId: Long, draft: CopyDraft): Long? = wrote { gateway.insertCopy(calendarId, draft) }
        override fun updateCopy(calendarId: Long, eventId: Long, draft: CopyDraft): Boolean =
            wrote { gateway.updateCopy(calendarId, eventId, draft) }
    }

    private inline fun <T> wrote(block: () -> T): T =
        try {
            block()
        } finally {
            quietUntil = SystemClock.elapsedRealtime() + ECHO_MS
        }

    private val active: Boolean get() = store.current.calendar.ready && gateway.hasPermission()

    fun start() {
        scope.launch {
            // The jellies only: settings and the sync's own notes do not start another round.
            store.data.map { it.jellies }.distinctUntilChanged().drop(1).debounce(1_500).collect { request() }
        }
        scope.launch {
            calendarChanged.debounce(2_000).collect { request() }
        }
        changed()
    }

    /** Mirroring was turned on or off, or another calendar was picked. */
    fun changed() {
        if (active) {
            if (observer == null) {
                observer = gateway.observe {
                    if (!running.value && SystemClock.elapsedRealtime() > quietUntil) calendarChanged.tryEmit(Unit)
                }
            }
            request()
        } else {
            observer?.let { gateway.stopObserving(it) }
            observer = null
        }
    }

    fun request() {
        if (active) scope.launch { sync() }
    }

    /**
     * The shared page's list of the shared jellies it shows (any thread). Ignored unless the copies
     * are turned on, and when it cannot be read.
     */
    fun onSharedSnapshot(json: String) {
        if (!store.current.calendar.mirrorShared) return
        sharedItems = SharedMirror.parse(json) ?: return
        request()
    }

    suspend fun calendars(): List<CalendarChoice> = withContext(Dispatchers.IO) {
        runCatching { gateway.calendars() }.getOrDefault(emptyList())
    }

    private suspend fun sync() {
        if (!lock.tryLock()) {
            again = true
            return
        }
        try {
            running.value = true
            do {
                again = false
                if (!active) break
                val result = withContext(Dispatchers.IO) { once() }
                store.recordCalendarSync(result)
            } while (again)
        } finally {
            running.value = false
            lock.unlock()
        }
        if (again) request()
    }

    private fun once(): SyncResult = try {
        val state = store.current.calendar
        val picked = gateway.calendar(state.calendarId)
        when {
            // Gone from the phone, or a backup from another phone where the number means another calendar.
            picked == null || (state.calendarOwner.isNotEmpty() && picked.owner != state.calendarOwner) ->
                SyncResult(error = "연동할 캘린더를 찾을 수 없어요. 다시 골라 주세요")
            !picked.writable -> SyncResult(error = SyncResult.CANNOT_WRITE)
            else -> withShared(CalendarMirror.sync(store, quiet))
        }
    } catch (e: SecurityException) {
        SyncResult(error = "캘린더 권한이 없어요")
    } catch (e: Exception) {
        SyncResult(error = "알 수 없는 문제 (${e.javaClass.simpleName})")
    }

    private fun withShared(result: SyncResult): SyncResult {
        val items = sharedItems ?: return result
        val state = store.current.calendar
        if (!state.mirrorShared) return result
        val shared = SharedMirror.reconcile(state, items, quiet, store.today())
        return result.copy(
            sharedWritten = shared.written,
            sharedDeleted = shared.deleted,
            error = result.error ?: SyncResult.CANNOT_WRITE.takeIf { shared.refused },
        )
    }

    /**
     * Deletes the events the app sent, shared copies included, and forgets every link; [onDone]
     * gets the count, -1 on failure.
     */
    fun removeSent(onDone: (Int) -> Unit) {
        scope.launch {
            val removed = lock.withLock {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val calendarId = store.current.calendar.calendarId
                        CalendarMirror.removeSent(store, quiet) + SharedMirror.removeAll(calendarId, quiet)
                    }.getOrDefault(-1)
                }
            }
            onDone(removed)
        }
    }

    /** The copies were turned off: deletes them and forgets the page's list. */
    fun removeShared(onDone: (Int) -> Unit) {
        sharedItems = null
        scope.launch {
            val removed = lock.withLock {
                withContext(Dispatchers.IO) {
                    runCatching { SharedMirror.removeAll(store.current.calendar.calendarId, quiet) }.getOrDefault(-1)
                }
            }
            onDone(removed)
        }
    }

    private companion object {
        const val ECHO_MS = 3_000L
    }
}
