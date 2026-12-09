package io.github.ckdgus6068.jellycalendar.core

import java.net.URLEncoder
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One jelly of a shared calendar as the shared page shows it: already opened on this phone by the
 * page, handed over as plain fields. Kept in memory only; the app never stores it.
 */
data class SharedItem(
    /** "<shared calendar id>:<jelly id>", the same on every phone. */
    val id: String,
    val title: String,
    val date: LocalDate,
    /** Null: no time set. The copy is then an all-day event. */
    val startMin: Int?,
    val durationMin: Int,
    val done: Boolean,
    /**
     * Put up by this account through the app ([SharedPush]): the person's own event, already in
     * their calendar, so no copy is made of it.
     */
    val ownPush: Boolean = false,
)

/** A copy of a shared jelly found in the calendar. */
data class SharedCopy(
    val eventId: Long,
    val itemId: String,
    val title: String,
    val description: String,
    val date: LocalDate,
    /** Null for an all-day event. */
    val startMin: Int?,
    val durationMin: Int,
    val recurring: Boolean = false,
)

/** What a copy holds. [startMin] null: an all-day event on [date]. */
data class CopyDraft(
    val title: String,
    val description: String,
    val date: LocalDate,
    val startMin: Int?,
    val durationMin: Int,
)

/** The calendar, as far as the copies go. Every call reaches only calendar [calendarId]. */
interface SharedCopyCalendar {
    /** Every event of the calendar with a shared marker, whenever it is. */
    fun copies(calendarId: Long): List<SharedCopy>

    fun insertCopy(calendarId: Long, draft: CopyDraft): Long?

    fun updateCopy(calendarId: Long, eventId: Long, draft: CopyDraft): Boolean

    fun delete(calendarId: Long, eventId: Long): Boolean
}

/** What one round of copies did. */
data class SharedResult(val written: Int = 0, val deleted: Int = 0, val refused: Boolean = false)

/**
 * Read-only copies of shared jellies in the picked calendar ([CalendarSyncState.mirrorShared]).
 *
 * The shared page opens the shared calendar with its key, as always, and hands the app the
 * jellies it shows. The key never reaches the app. The copies only go one way: they are never
 * taken in as jellies ([CalendarMirror] skips the shared marker), and an edit to a copy is put
 * back at the next round.
 */
object SharedMirror {
    const val TITLE_PREFIX = "공유 · "

    /** New copies per round, the ones nearest today; the rest follow in the next rounds. */
    const val INSERT_LIMIT = 300

    /** How a copy's marker line starts; the calendar is searched for it. */
    const val MARKER_PREFIX = "#jelly-shared v1 "
    private const val NOTE = "젤리 캘린더 공유 달력의 읽기 전용 사본이에요. 여기서 고쳐도 공유 달력에는 반영되지 않아요."

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private class Wire(val items: List<WireItem> = emptyList())

    @Serializable
    private class WireItem(
        val id: String = "",
        val title: String = "",
        val date: String = "",
        val start: Int? = null,
        val duration: Int = 60,
        val done: Boolean = false,
        val mine: Boolean = false,
    )

    /**
     * The page's list: `{"items":[{"id","title","date":"yyyy-MM-dd","start":minutes|null,
     * "duration","done","mine"}]}` ("mine": put up by this account through the app; an older page
     * leaves it out). Null when it cannot be read, so a broken message changes nothing.
     */
    fun parse(text: String): List<SharedItem>? {
        if (text.length > MAX_TEXT) return null
        val wire = runCatching { json.decodeFromString(Wire.serializer(), text) }.getOrNull() ?: return null
        return wire.items.asSequence().take(MAX_ITEMS).mapNotNull { w ->
            val date = runCatching { LocalDate.parse(w.date) }.getOrNull() ?: return@mapNotNull null
            val title = plain(w.title)
            if (w.id.isBlank() || title.isEmpty()) return@mapNotNull null
            SharedItem(
                id = w.id.take(MAX_ID),
                title = title.take(MAX_TITLE),
                date = date,
                startMin = w.start?.takeIf { it in 0 until DAY_MIN },
                durationMin = w.duration.coerceIn(MIN_DURATION, DAY_MIN),
                done = w.done,
                ownPush = w.mine,
            )
        }.toList()
    }

    fun draft(item: SharedItem): CopyDraft = CopyDraft(
        title = TITLE_PREFIX + plain(item.title),
        description = "$NOTE\n\n" + MARKER_PREFIX +
            "id=${URLEncoder.encode(item.id, "UTF-8")}; flavor=0; " +
            "status=${if (item.done) JellyStatus.DONE.name else JellyStatus.PLANNED.name}; pinned=0",
        date = item.date,
        startMin = item.startMin,
        durationMin = if (item.startMin == null) DAY_MIN else item.durationMin,
    )

    /** Which shared jelly an event's description copies, or null when it is not a copy. */
    fun itemIdOf(description: String?): String? =
        MarkerCodec.parse(description).second?.takeIf { it.shared }?.jellyId

    /**
     * Brings the copies in line with [items], the whole list the page shows: a missing copy is
     * written (only within the sync window), a changed one is put back, and a copy of a jelly no
     * longer in the list is deleted. Nothing but copies is ever touched.
     */
    fun reconcile(
        state: CalendarSyncState,
        items: List<SharedItem>,
        calendar: SharedCopyCalendar,
        today: LocalDate,
    ): SharedResult {
        if (!state.ready || !state.mirrorShared) return SharedResult()
        val calendarId = state.calendarId
        val wanted = items.associateBy { it.id }
        val kept = HashSet<String>()
        var written = 0
        var deleted = 0

        for (copy in calendar.copies(calendarId).sortedBy { it.eventId }) {
            val item = wanted[copy.itemId]
            // Gone from the shared calendar, a second copy of the same jelly, or made repeating
            // in the calendar (written anew below, as a single event).
            if (item == null || copy.itemId in kept || copy.recurring) {
                if (calendar.delete(calendarId, copy.eventId)) deleted++
                continue
            }
            kept += copy.itemId
            val draft = draft(item)
            if (!matches(copy, draft) && calendar.updateCopy(calendarId, copy.eventId, draft)) written++
        }

        val from = today.minusDays(state.windowPastDays.toLong())
        val to = today.plusDays(state.windowFutureDays.toLong())
        val missing = wanted.values
            .filter { it.id !in kept && !it.date.isBefore(from) && !it.date.isAfter(to) }
            .sortedBy { abs(ChronoUnit.DAYS.between(today, it.date)) }
            .take(INSERT_LIMIT)
        for (item in missing) {
            if (calendar.insertCopy(calendarId, draft(item)) == null) return SharedResult(written, deleted, refused = true)
            written++
        }
        return SharedResult(written, deleted)
    }

    /** Deletes every copy in calendar [calendarId]; returns how many went. */
    fun removeAll(calendarId: Long, calendar: SharedCopyCalendar): Int {
        if (calendarId <= 0L) return 0
        return calendar.copies(calendarId).count { calendar.delete(calendarId, it.eventId) }
    }

    /**
     * Whether a copy still says what it should. Only what the copy is for is compared (title, day,
     * time, done), not the description's text: the calendar's own sync may rewrite that (line
     * breaks, spacing), and a copy that never matched would be written again on every round.
     */
    private fun matches(copy: SharedCopy, draft: CopyDraft): Boolean =
        plain(copy.title) == draft.title &&
            MarkerCodec.parse(copy.description).second == MarkerCodec.parse(draft.description).second &&
            copy.date == draft.date &&
            copy.startMin == draft.startMin &&
            copy.durationMin == draft.durationMin

    private val SPACES = Regex("\\s+")

    private fun plain(text: String): String = text.replace(SPACES, " ").trim()

    private const val DAY_MIN = 24 * 60
    private const val MIN_DURATION = 5
    private const val MAX_TEXT = 2_000_000
    private const val MAX_ITEMS = 5_000
    private const val MAX_ID = 200
    private const val MAX_TITLE = 200
}
