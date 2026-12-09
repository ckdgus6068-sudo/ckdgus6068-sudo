package io.github.ckdgus6068.jellycalendar.core

import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlinx.serialization.Serializable

/**
 * Mirroring jellies into a calendar on the phone, and back. Picked from the phone's calendars, it
 * is normally a Google account's calendar: Google's own sync then carries what the app writes to
 * the cloud, the web and every app that reads that calendar, and brings their changes down.
 *
 * Kept in [AppData.calendar]. Fields are only ever added, so older backups load with the defaults.
 */
@Serializable
data class CalendarSyncState(
    val enabled: Boolean = false,
    /** The calendar's row in this phone's calendar storage; -1 until one is picked. */
    val calendarId: Long = -1L,
    val calendarName: String = "",
    /** The account the calendar belongs to, e.g. someone@gmail.com. */
    val accountName: String = "",
    /** "com.google" for a Google account. */
    val accountType: String = "",
    /**
     * The calendar's own address (OWNER_ACCOUNT), the same on every phone. A backup restored on
     * another phone can then tell that [calendarId] no longer means this calendar.
     */
    val calendarOwner: String = "",
    val windowPastDays: Int = 30,
    val windowFutureDays: Int = 365,
    /** Days laid down by repeating jellies (routines, shifts) are sent too. */
    val includeRoutineJellies: Boolean = false,
    val lastSyncAt: Long = 0L,
    val lastSyncSummary: String = "",
    val links: List<CalendarLink> = emptyList(),
    /**
     * Read-only copies of the shared calendar's jellies ([SharedMirror]). Off until turned on,
     * since the copies are not end-to-end encrypted like the shared calendar itself.
     */
    val mirrorShared: Boolean = false,
    /**
     * Puts the jellies (and tagged all-day events) that came from the calendar up in a shared
     * calendar too ([SharedPush]), through the shared page, which holds the keys. Off until turned on.
     */
    val shareToShared: Boolean = false,
    /** True: only what carries [shareTag]. False: everything that qualifies. */
    val shareTagOnly: Boolean = true,
    /** Marks what to put up; taken out of the title on the way. */
    val shareTag: String = "[공유]",
    /** Sends the jelly's note too; otherwise only the title, day and time. */
    val shareNotes: Boolean = false,
    /** The shared calendar to put things in; "" until the shared page has picked one (the one open there). */
    val shareSpaceId: String = "",
    /** What the app has put up, so that it never changes or deletes anything else. */
    val shareLinks: List<SharedLink> = emptyList(),
    val shareLastAt: Long = 0L,
    val shareLastSummary: String = "",
    /** Turned off with "지우기": what was put up is deleted, then this goes back to false. */
    val sharePurge: Boolean = false,
) {
    val ready: Boolean get() = enabled && calendarId > 0L

    /** Something is to be sent to the shared page: putting up, or taking down after turning it off. */
    val sharing: Boolean get() = ready && (shareToShared || (sharePurge && shareLinks.isNotEmpty()))
}

/**
 * One jelly tied to one calendar event. The fingerprints ([MirrorHash]) are those of the two sides
 * when they last agreed: a side whose fingerprint moved on has changed since.
 */
@Serializable
data class CalendarLink(
    val jellyId: String,
    val eventId: Long,
    /** [ORIGIN_APP]: sent from the app. [ORIGIN_CALENDAR]: taken in from the calendar. */
    val origin: String = ORIGIN_APP,
    val syncedJellyHash: String = "",
    val syncedEventHash: String = "",
    val lastSyncedAt: Long = 0L,
) {
    companion object {
        const val ORIGIN_APP = "app"
        const val ORIGIN_CALENDAR = "calendar"
    }
}

/** A calendar on the phone, as offered in settings. */
data class CalendarChoice(
    val id: Long,
    val displayName: String,
    val accountName: String,
    val accountType: String,
    /** OWNER_ACCOUNT: an address that names the calendar itself. */
    val owner: String,
    val isPrimary: Boolean,
    val writable: Boolean,
    val visible: Boolean,
) {
    val isGoogle: Boolean get() = accountType == "com.google"

    /**
     * Someone else's calendar shared with this account. The account's own extra calendars have an
     * address of Google's (…@group.calendar.google.com), not a person's.
     */
    val sharedWithMe: Boolean
        get() = owner.isNotEmpty() && !owner.equals(accountName, ignoreCase = true) &&
            !owner.contains("calendar.google.com")
}

/** An event as read from the calendar: its words, and its time on this phone's clock. */
data class RemoteEvent(
    val eventId: Long,
    val title: String,
    /** The description without the marker line. */
    val note: String,
    val marker: JellyMarker?,
    val date: LocalDate,
    /** Minutes after midnight of [date]; 0 for an all-day event. */
    val startMin: Int,
    val durationMin: Int,
    val allDay: Boolean = false,
    val cancelled: Boolean = false,
    /** A repeating event, or one changed occurrence of it. */
    val recurring: Boolean = false,
)

/** What the app writes for a jelly. Always a timed event: the app has no all-day jellies. */
data class EventDraft(
    val title: String,
    val description: String,
    val date: LocalDate,
    val startMin: Int,
    val durationMin: Int,
) {
    companion object {
        fun of(jelly: Jelly): EventDraft = EventDraft(
            title = jelly.title,
            description = MarkerCodec.encode(jelly),
            date = jelly.date!!,
            startMin = jelly.startMin!!,
            durationMin = jelly.durationMin,
        )
    }
}

/** The last line of an event the app wrote: which jelly it is, and what the calendar cannot hold. */
data class JellyMarker(
    val jellyId: String,
    val flavor: Int = 0,
    val statusName: String = JellyStatus.PLANNED.name,
    val pinned: Boolean = false,
    /** A read-only copy of a shared jelly ([SharedMirror]): never taken in as a jelly. */
    val shared: Boolean = false,
)

/**
 * The calendar on the phone, as the mirror sees it. Every call reaches only calendar [calendarId]:
 * an event of any other calendar is never read, changed or deleted.
 */
interface EventCalendar {
    /** The events that overlap [from]..[to] (both whole days, the phone's time). */
    fun events(calendarId: Long, from: LocalDate, to: LocalDate): List<RemoteEvent>

    /** Of [eventIds], the ones still in the calendar (not deleted, not cancelled), whenever they are. */
    fun alive(calendarId: Long, eventIds: Collection<Long>): Set<Long>

    /** The new event's id, or null when the calendar refused it (read-only, no permission). */
    fun insert(calendarId: Long, draft: EventDraft): Long?

    fun update(calendarId: Long, eventId: Long, draft: EventDraft): Boolean

    fun delete(calendarId: Long, eventId: Long): Boolean
}

/**
 * The marker line at the end of an event's description:
 * `#jelly v1 id=<jelly id, URL-encoded>; flavor=<n>; status=<PLANNED|DONE|MISSED>; pinned=<0|1>`.
 * It follows the person's note after an empty line. Reading is forgiving: the last marker anywhere
 * counts, and line breaks the calendar's web page turned into `<br>` are read as line breaks.
 */
object MarkerCodec {
    private const val PREFIX = "#jelly v1 "
    private const val SHARED_PREFIX = "#jelly-shared v1 "
    private val LINE_BREAK = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)

    fun encode(jelly: Jelly): String {
        val marker = PREFIX +
            "id=${URLEncoder.encode(jelly.id, "UTF-8")}; flavor=${jelly.flavor}; " +
            "status=${jelly.status.name}; pinned=${if (jelly.pinned) 1 else 0}"
        val note = clean(jelly.note)
        return if (note.isEmpty()) marker else "$note\n\n$marker"
    }

    /** The person's note, and the marker if there is one. */
    fun parse(description: String?): Pair<String, JellyMarker?> {
        if (description.isNullOrBlank()) return "" to null
        val text = description.replace("\r\n", "\n").replace(LINE_BREAK, "\n")
        val plain = text.lastIndexOf(PREFIX)
        val shared = text.lastIndexOf(SHARED_PREFIX)
        val at = maxOf(plain, shared)
        if (at < 0) return clean(text) to null
        val isShared = at == shared
        val end = text.indexOf('\n', at).let { if (it < 0) text.length else it }
        val fields = text.substring(at + if (isShared) SHARED_PREFIX.length else PREFIX.length, end)
            .split(';')
            .mapNotNull { part ->
                val i = part.indexOf('=')
                if (i <= 0) null else part.substring(0, i).trim() to part.substring(i + 1).trim()
            }
            .toMap()
        val id = fields["id"]
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
            ?: return clean(text) to null
        val marker = JellyMarker(
            jellyId = id,
            flavor = fields["flavor"]?.toIntOrNull() ?: 0,
            statusName = fields["status"]?.takeIf { s -> JellyStatus.entries.any { it.name == s } }
                ?: JellyStatus.PLANNED.name,
            pinned = fields["pinned"] == "1",
            shared = isShared,
        )
        return clean(text.substring(0, at) + text.substring(end)) to marker
    }

    private fun clean(text: String): String = text.replace("\r\n", "\n").trim()
}

/**
 * The fingerprint of what a jelly and its event have in common. Both sides go through the same
 * [canonical] form, so an event just written from a jelly has the jelly's fingerprint.
 * Left out: what only the app knows (repeats, wake-up ties, carrying over, when it was made).
 */
object MirrorHash {
    fun of(jelly: Jelly): String = canonical(
        jelly.title, jelly.date, jelly.startMin, jelly.durationMin, jelly.note,
        jelly.status.name, jelly.pinned, jelly.flavor,
    )

    fun of(event: RemoteEvent): String = canonical(
        event.title, event.date, event.startMin, event.durationMin, event.note,
        event.marker?.statusName ?: JellyStatus.PLANNED.name, event.marker?.pinned ?: false,
        event.marker?.flavor ?: 0,
    )

    private fun canonical(
        title: String,
        date: LocalDate?,
        startMin: Int?,
        durationMin: Int,
        note: String,
        status: String,
        pinned: Boolean,
        flavor: Int,
    ): String {
        val text = listOf(
            title, date?.toString() ?: "-", startMin?.toString() ?: "-", durationMin.toString(),
            note.replace("\r\n", "\n").trim(), status, if (pinned) "1" else "0", flavor.toString(),
        ).joinToString("\u001f")
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }
}

/** What one sync did, for the line under "지금 동기화". */
data class SyncResult(
    val pushed: Int = 0,
    val pulled: Int = 0,
    val deletedLocal: Int = 0,
    val deletedRemote: Int = 0,
    val conflicts: Int = 0,
    val skippedRecurring: Int = 0,
    val skippedAllDay: Int = 0,
    /** Copies of shared jellies written or put back, and deleted. */
    val sharedWritten: Int = 0,
    val sharedDeleted: Int = 0,
    val error: String? = null,
) {
    val ok: Boolean get() = error == null

    fun summary(): String {
        if (error != null) return "동기화 실패: $error"
        val parts = ArrayList<String>()
        if (pushed > 0) parts += "보냄 ${pushed}개"
        if (pulled > 0) parts += "받음 ${pulled}개"
        if (deletedRemote > 0) parts += "캘린더에서 지움 ${deletedRemote}개"
        if (deletedLocal > 0) parts += "앱에서 지움 ${deletedLocal}개"
        if (conflicts > 0) parts += "충돌 ${conflicts}건(앱 우선)"
        if (sharedWritten > 0) parts += "공유 사본 ${sharedWritten}개 맞춤"
        if (sharedDeleted > 0) parts += "공유 사본 ${sharedDeleted}개 지움"
        val changed = if (parts.isEmpty()) "바뀐 게 없어요" else parts.joinToString(" · ")
        val skipped = ArrayList<String>()
        if (skippedRecurring > 0) skipped += "반복 일정 ${skippedRecurring}개"
        if (skippedAllDay > 0) skipped += "종일 일정 ${skippedAllDay}개"
        return if (skipped.isEmpty()) changed else "$changed (${skipped.joinToString(", ")}는 건너뜀)"
    }

    companion object {
        const val CANNOT_WRITE = "이 캘린더에는 쓸 수 없어요"
    }
}

/**
 * One round of mirroring between [JellyStore] and an [EventCalendar].
 *
 * Rules:
 *  1. Pull first, then push, so that nothing is written twice.
 *  2. Pull changes a jelly only when it has not changed here since the last sync. When both sides
 *     changed, the app wins: the conflict is counted and push writes the jelly over the event.
 *  3. An event the app has not taken in (no link) is only read. Taking it in ties it to a jelly,
 *     and from then on the two are mirrored: deleting the jelly deletes the event.
 *  4. Repeating events and all-day events are left alone (the app has neither). Neither are events
 *     before today taken in: they would only pile up as missed jellies.
 *  5. An event that is gone deletes its jelly, unless the jelly changed here meanwhile (then the
 *     event is written anew) or the event's marker turns up on another event (rows rebuilt by
 *     the phone: the jelly is tied to that one instead).
 *  6. Every change to the jellies is one atomic step over the latest data, so an edit made while
 *     the calendar is read is never overwritten.
 */
object CalendarMirror {
    /** The first sync sends at most this many jellies, the ones nearest today; the rest follow later. */
    const val FIRST_PUSH_LIMIT = 200

    fun sync(store: JellyStore, calendar: EventCalendar): SyncResult {
        val state = store.current.calendar
        if (!state.ready) return SyncResult()
        val calendarId = state.calendarId
        val today = store.today()
        val now = store.nowMillis()
        val from = today.minusDays(state.windowPastDays.toLong())
        val to = today.plusDays(state.windowFutureDays.toLong())

        val remote = calendar.events(calendarId, from, to)
        val seen = remote.filterNot { it.cancelled }.map { it.eventId }.toSet()
        val unseen = state.links.map { it.eventId }.filterNot { it in seen }
        val alive = if (unseen.isEmpty()) emptySet() else calendar.alive(calendarId, unseen)

        var pull = Pull()
        store.mirror { data ->
            if (data.calendar.calendarId != calendarId) return@mirror data
            val plan = planPull(data, remote, seen, alive, from, to, today, now, store::newId)
            pull = plan
            applyPull(data, plan)
        }
        val push = push(store, calendar, calendarId, remote, from, to, today, now)
        return push.copy(
            pulled = pull.pulled,
            deletedLocal = pull.deletedLocal,
            conflicts = pull.conflicts,
            skippedRecurring = pull.skippedRecurring,
            skippedAllDay = pull.skippedAllDay,
        )
    }

    /**
     * After mirroring is turned off, when the person asks for it: deletes the events the app sent
     * (not the ones it took in) and forgets every link. Returns how many events were deleted.
     */
    fun removeSent(store: JellyStore, calendar: EventCalendar): Int {
        val state = store.current.calendar
        var removed = 0
        if (state.calendarId > 0L) {
            for (link in state.links) {
                if (link.origin == CalendarLink.ORIGIN_APP && calendar.delete(state.calendarId, link.eventId)) removed++
            }
        }
        store.mirror { it.copy(calendar = it.calendar.copy(links = emptyList())) }
        return removed
    }

    // ------------------------------------------------------------------------------------ pull

    internal data class Pull(
        val upserts: List<Jelly> = emptyList(),
        val deletes: Set<String> = emptySet(),
        val links: List<CalendarLink> = emptyList(),
        val dropEvents: Set<Long> = emptySet(),
        val pulled: Int = 0,
        val conflicts: Int = 0,
        val deletedLocal: Int = 0,
        val skippedRecurring: Int = 0,
        val skippedAllDay: Int = 0,
    )

    internal fun planPull(
        data: AppData,
        remote: List<RemoteEvent>,
        seen: Set<Long>,
        alive: Set<Long>,
        from: LocalDate,
        to: LocalDate,
        today: LocalDate,
        now: Long,
        newId: () -> String,
    ): Pull {
        val links = data.calendar.links
        val byEvent = links.associateBy { it.eventId }
        val byJelly = links.associateBy { it.jellyId }
        val jellyById = data.jellies.associateBy { it.id }
        val dead = links.map { it.eventId }.filter { it !in seen && it !in alive }.toSet()

        val upserts = ArrayList<Jelly>()
        val newLinks = ArrayList<CalendarLink>()
        val deletes = HashSet<String>()
        val dropEvents = HashSet<Long>()
        // Jellies tied to an event in this round.
        val tied = HashSet<String>()
        var pulled = 0
        var conflicts = 0
        var deletedLocal = 0
        var skippedRecurring = 0
        var skippedAllDay = 0

        // Free to be tied: no link yet, or only one to an event that is gone.
        fun free(jelly: Jelly): Boolean =
            jelly.id !in tied && (byJelly[jelly.id]?.let { it.eventId in dead } ?: true)

        fun tie(jelly: Jelly, event: RemoteEvent, origin: String) {
            val jellyHash = MirrorHash.of(jelly)
            val eventHash = MirrorHash.of(event)
            // When the two differ, the jelly counts as changed, so push writes it over the event.
            newLinks += CalendarLink(
                jellyId = jelly.id,
                eventId = event.eventId,
                origin = origin,
                syncedJellyHash = if (jellyHash == eventHash) jellyHash else "",
                syncedEventHash = eventHash,
                lastSyncedAt = now,
            )
            tied += jelly.id
        }

        for (event in remote) {
            if (event.cancelled) continue
            // A copy of a shared jelly is never taken in, nor counted as skipped.
            if (event.marker?.shared == true) continue
            if (event.recurring) {
                skippedRecurring++
                continue
            }
            val link = byEvent[event.eventId]
            if (event.allDay) {
                // A tied event that became all-day is left as it is, and so is its jelly.
                if (link == null) skippedAllDay++
                continue
            }
            if (event.date.isBefore(from) || event.date.isAfter(to)) continue

            if (link == null) {
                val known = event.marker?.jellyId?.let { jellyById[it] }
                // Without a marker, a jelly of the same title and time is the same thing (an event
                // taken in before a backup was restored, or one written in both places).
                val twin = if (event.marker != null) {
                    null
                } else {
                    data.jellies.firstOrNull {
                        it.isScheduled && free(it) && it.title == event.title &&
                            it.date == event.date && it.startMin == event.startMin
                    }
                }
                when {
                    // The app's own event, untied (a restored backup, rebuilt rows): tie it again.
                    known != null -> if (known.isScheduled && free(known)) {
                        tie(known, event, byJelly[known.id]?.origin ?: CalendarLink.ORIGIN_APP)
                    }
                    twin != null -> tie(twin, event, CalendarLink.ORIGIN_CALENDAR)
                    event.date.isBefore(today) -> Unit
                    else -> {
                        val fresh = Jelly(
                            id = newId(),
                            title = event.title.ifBlank { "(제목 없음)" },
                            flavor = event.marker?.flavor ?: 0,
                            durationMin = event.durationMin.coerceIn(Planner.MIN_DURATION, Planner.MAX_DURATION),
                            date = event.date,
                            startMin = event.startMin,
                            // An appointment that passes unfinished is missed, not carried to the tray.
                            carryOver = false,
                            note = event.note,
                            createdAt = now,
                        )
                        upserts += fresh
                        newLinks += CalendarLink(
                            jellyId = fresh.id,
                            eventId = event.eventId,
                            origin = CalendarLink.ORIGIN_CALENDAR,
                            syncedJellyHash = MirrorHash.of(fresh),
                            syncedEventHash = MirrorHash.of(event),
                            lastSyncedAt = now,
                        )
                        tied += fresh.id
                        pulled++
                    }
                }
                continue
            }

            // Deleted here: push deletes the event. In the tray: push decides.
            val jelly = jellyById[link.jellyId] ?: continue
            if (!jelly.isScheduled) continue
            if (MirrorHash.of(event) == link.syncedEventHash) continue
            if (MirrorHash.of(jelly) != link.syncedJellyHash) {
                conflicts++
                continue
            }
            val updated = fromEvent(jelly, event, now)
            upserts += updated
            newLinks += link.copy(
                syncedJellyHash = MirrorHash.of(updated),
                syncedEventHash = MirrorHash.of(event),
                lastSyncedAt = now,
            )
            pulled++
        }

        for (link in links) {
            if (link.eventId !in dead) continue
            dropEvents += link.eventId
            if (link.jellyId in tied) continue
            val jelly = jellyById[link.jellyId] ?: continue
            val date = jelly.date
            if (link.lastSyncedAt <= 0L || !jelly.isScheduled || date == null || date.isBefore(from) || date.isAfter(to)) continue
            if (MirrorHash.of(jelly) != link.syncedJellyHash) {
                // Changed here meanwhile: the jelly stays, and push sends it as a new event.
                conflicts++
                continue
            }
            deletes += jelly.id
            deletedLocal++
        }

        return Pull(upserts, deletes, newLinks, dropEvents, pulled, conflicts, deletedLocal, skippedRecurring, skippedAllDay)
    }

    /** [jelly] as changed in the calendar. What only the app knows stays as it was. */
    private fun fromEvent(jelly: Jelly, event: RemoteEvent, now: Long): Jelly {
        val status = event.marker?.statusName
            ?.let { name -> JellyStatus.entries.firstOrNull { it.name == name } }
            ?: jelly.status
        val moved = jelly.date != event.date || jelly.startMin != event.startMin
        return jelly.copy(
            title = event.title.ifBlank { jelly.title },
            date = event.date,
            startMin = event.startMin,
            durationMin = event.durationMin.coerceIn(Planner.MIN_DURATION, Planner.MAX_DURATION),
            note = event.note,
            pinned = event.marker?.pinned ?: jelly.pinned,
            status = status,
            completedAt = if (status == JellyStatus.DONE) jelly.completedAt ?: now else null,
            // Moved by hand elsewhere: no longer follows the alarm, and routine edits leave it alone.
            wakeAnchored = jelly.wakeAnchored && !moved,
            detached = jelly.detached || (moved && jelly.routineId != null),
        )
    }

    internal fun applyPull(data: AppData, pull: Pull): AppData {
        if (pull.upserts.isEmpty() && pull.deletes.isEmpty() && pull.links.isEmpty() && pull.dropEvents.isEmpty()) {
            return data
        }
        var result = data
        for (jelly in pull.upserts) result = Planner.upsertJelly(result, jelly)
        for (id in pull.deletes) result = Planner.deleteJelly(result, id)
        return result.copy(calendar = result.calendar.withLinks(pull.links, pull.dropEvents))
    }

    // ------------------------------------------------------------------------------------ push

    private fun push(
        store: JellyStore,
        calendar: EventCalendar,
        calendarId: Long,
        remote: List<RemoteEvent>,
        from: LocalDate,
        to: LocalDate,
        today: LocalDate,
        now: Long,
    ): SyncResult {
        val data = store.current
        val state = data.calendar
        if (!state.ready || state.calendarId != calendarId) return SyncResult()
        val byJelly = state.links.associateBy { it.jellyId }
        val remoteById = remote.associateBy { it.eventId }

        var pushed = 0
        var deletedRemote = 0
        var error: String? = null
        val newLinks = ArrayList<CalendarLink>()
        val dropEvents = HashSet<Long>()

        val wanted = data.jellies.filter { j ->
            val date = j.date
            j.isScheduled && date != null && !date.isBefore(from) && !date.isAfter(to) &&
                (state.includeRoutineJellies || j.routineId == null || byJelly.containsKey(j.id))
        }
        val targets = if (state.links.isEmpty() && wanted.size > FIRST_PUSH_LIMIT) {
            wanted.sortedBy { abs(ChronoUnit.DAYS.between(today, it.date)) }.take(FIRST_PUSH_LIMIT)
        } else {
            wanted
        }

        for (jelly in targets) {
            val link = byJelly[jelly.id]
            val hash = MirrorHash.of(jelly)
            if (link == null) {
                val eventId = calendar.insert(calendarId, EventDraft.of(jelly))
                if (eventId == null) {
                    error = SyncResult.CANNOT_WRITE
                    break
                }
                newLinks += CalendarLink(jelly.id, eventId, CalendarLink.ORIGIN_APP, hash, hash, now)
                pushed++
            } else if (link.syncedJellyHash != hash) {
                if (calendar.update(calendarId, link.eventId, EventDraft.of(jelly))) {
                    newLinks += link.copy(syncedJellyHash = hash, syncedEventHash = hash, lastSyncedAt = now)
                    pushed++
                } else {
                    // The event is gone: the jelly is sent as a new one next time.
                    dropEvents += link.eventId
                }
            }
        }

        for (link in state.links) {
            val jelly = data.jelly(link.jellyId)
            when {
                // Deleted in the app: so is its event (only ever one the app is tied to).
                jelly == null -> {
                    if (calendar.delete(calendarId, link.eventId)) deletedRemote++
                    dropEvents += link.eventId
                }
                // Put back in the tray: a coming event goes too; a past one stays as a record.
                !jelly.isScheduled -> {
                    val event = remoteById[link.eventId]
                    if (event != null && !event.date.isBefore(today)) {
                        if (calendar.delete(calendarId, link.eventId)) deletedRemote++
                        dropEvents += link.eventId
                    }
                }
            }
        }

        if (newLinks.isNotEmpty() || dropEvents.isNotEmpty()) {
            store.mirror { d ->
                if (d.calendar.calendarId != calendarId) d
                else d.copy(calendar = d.calendar.withLinks(newLinks, dropEvents))
            }
        }
        return SyncResult(pushed = pushed, deletedRemote = deletedRemote, error = error)
    }

    /** Links without [dropEvents], with [upserts] replacing any earlier link of the same jelly or event. */
    private fun CalendarSyncState.withLinks(upserts: List<CalendarLink>, dropEvents: Set<Long>): CalendarSyncState {
        val replacedJellies = upserts.map { it.jellyId }.toSet()
        val replacedEvents = upserts.map { it.eventId }.toSet()
        val kept = links.filterNot {
            it.eventId in dropEvents || it.jellyId in replacedJellies || it.eventId in replacedEvents
        }
        return copy(links = kept + upserts.filterNot { it.eventId in dropEvents })
    }
}
