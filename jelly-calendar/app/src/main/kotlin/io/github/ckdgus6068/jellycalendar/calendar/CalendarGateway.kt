package io.github.ckdgus6068.jellycalendar.calendar

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import io.github.ckdgus6068.jellycalendar.core.CalendarChoice
import io.github.ckdgus6068.jellycalendar.core.CopyDraft
import io.github.ckdgus6068.jellycalendar.core.EventCalendar
import io.github.ckdgus6068.jellycalendar.core.EventDraft
import io.github.ckdgus6068.jellycalendar.core.MarkerCodec
import io.github.ckdgus6068.jellycalendar.core.RemoteEvent
import io.github.ckdgus6068.jellycalendar.core.SharedCopy
import io.github.ckdgus6068.jellycalendar.core.SharedCopyCalendar
import io.github.ckdgus6068.jellycalendar.core.SharedMirror
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The phone's calendar storage, the only place the app touches it. A Google account's calendar
 * there is carried to Google by the phone's own sync, so the app needs no network and no sign-in.
 *
 * Every read and write names the calendar: an event of another calendar is never touched. The
 * app's own notes go only into the description (the marker line), never into the SYNC_DATA or
 * extended-property columns, which belong to Google's sync. Call from a background thread.
 */
class CalendarGateway(context: Context) : EventCalendar, SharedCopyCalendar {
    private val context = context.applicationContext
    private val resolver get() = context.contentResolver
    private val zone: ZoneId get() = ZoneId.systemDefault()

    fun canRead(): Boolean = granted(Manifest.permission.READ_CALENDAR)

    fun canWrite(): Boolean = granted(Manifest.permission.WRITE_CALENDAR)

    fun hasPermission(): Boolean = canRead() && canWrite()

    private fun granted(permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** The phone's calendars: Google accounts first, the account's own before shared ones. */
    fun calendars(): List<CalendarChoice> {
        if (!canRead()) return emptyList()
        val projection = arrayOf(
            Calendars._ID,
            Calendars.CALENDAR_DISPLAY_NAME,
            Calendars.ACCOUNT_NAME,
            Calendars.ACCOUNT_TYPE,
            Calendars.OWNER_ACCOUNT,
            Calendars.IS_PRIMARY,
            Calendars.CALENDAR_ACCESS_LEVEL,
            Calendars.VISIBLE,
        )
        val found = ArrayList<CalendarChoice>()
        resolver.query(Calendars.CONTENT_URI, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val account = c.getString(2).orEmpty()
                found += CalendarChoice(
                    id = c.getLong(0),
                    displayName = c.getString(1)?.takeIf { it.isNotBlank() } ?: "(이름 없음)",
                    accountName = account,
                    accountType = c.getString(3).orEmpty(),
                    owner = c.getString(4).orEmpty(),
                    isPrimary = !c.isNull(5) && c.getInt(5) == 1,
                    writable = c.getInt(6) >= Calendars.CAL_ACCESS_CONTRIBUTOR,
                    visible = c.getInt(7) == 1,
                )
            }
        }
        return found.sortedWith(
            compareBy<CalendarChoice>(
                { !it.isGoogle },
                { it.accountName },
                { it.sharedWithMe },
                { !it.isPrimary },
                { it.displayName },
            ),
        )
    }

    fun calendar(id: Long): CalendarChoice? = calendars().firstOrNull { it.id == id }

    override fun events(calendarId: Long, from: LocalDate, to: LocalDate): List<RemoteEvent> {
        if (!canRead()) return emptyList()
        val zone = zone
        val fromMillis = from.atStartOfDay(zone).toInstant().toEpochMilli()
        val toMillis = to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val projection = arrayOf(
            Events._ID,
            Events.TITLE,
            Events.DESCRIPTION,
            Events.DTSTART,
            Events.DTEND,
            Events.ALL_DAY,
            Events.RRULE,
            Events.ORIGINAL_ID,
            Events.STATUS,
        )
        // A repeating event keeps DTEND empty (it has a DURATION), so it is found by its start alone.
        val selection = "${Events.CALENDAR_ID} = ? AND ${Events.DELETED} = 0 AND ${Events.DTSTART} < ? AND " +
            "(${Events.DTEND} > ? OR (${Events.DTEND} IS NULL AND ${Events.DTSTART} >= ?))"
        val args = arrayOf(calendarId.toString(), toMillis.toString(), fromMillis.toString(), fromMillis.toString())
        val found = ArrayList<RemoteEvent>()
        resolver.query(Events.CONTENT_URI, projection, selection, args, null)?.use { c ->
            while (c.moveToNext()) {
                val start = c.getLong(3)
                val end = if (c.isNull(4)) start else c.getLong(4)
                val allDay = c.getInt(5) == 1
                val (note, marker) = MarkerCodec.parse(c.getString(2))
                val date: LocalDate
                val startMin: Int
                if (allDay) {
                    // All-day events are counted in UTC days.
                    date = Instant.ofEpochMilli(start).atZone(ZoneOffset.UTC).toLocalDate()
                    startMin = 0
                } else {
                    val at = Instant.ofEpochMilli(start).atZone(zone)
                    date = at.toLocalDate()
                    startMin = at.hour * 60 + at.minute
                }
                found += RemoteEvent(
                    eventId = c.getLong(0),
                    title = c.getString(1).orEmpty(),
                    note = note,
                    marker = marker,
                    date = date,
                    startMin = startMin,
                    durationMin = ((end - start) / 60_000L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                    allDay = allDay,
                    cancelled = !c.isNull(8) && c.getInt(8) == Events.STATUS_CANCELED,
                    recurring = !c.getString(6).isNullOrBlank() || !c.getString(7).isNullOrBlank(),
                )
            }
        }
        return found
    }

    override fun alive(calendarId: Long, eventIds: Collection<Long>): Set<Long> {
        if (!canRead() || eventIds.isEmpty()) return emptySet()
        val alive = HashSet<Long>()
        for (chunk in eventIds.distinct().chunked(200)) {
            val selection = "${Events.CALENDAR_ID} = ? AND ${Events.DELETED} = 0 AND " +
                "(${Events.STATUS} IS NULL OR ${Events.STATUS} != ${Events.STATUS_CANCELED}) AND " +
                "${Events._ID} IN (${chunk.joinToString(",") { "?" }})"
            val args = arrayOf(calendarId.toString()) + chunk.map { it.toString() }
            resolver.query(Events.CONTENT_URI, arrayOf(Events._ID), selection, args, null)?.use { c ->
                while (c.moveToNext()) alive += c.getLong(0)
            }
        }
        return alive
    }

    /** No reminder is added: the app's alarms are set in the clock app. */
    override fun insert(calendarId: Long, draft: EventDraft): Long? {
        if (!canWrite()) return null
        val values = values(draft).apply {
            put(Events.CALENDAR_ID, calendarId)
            put(Events.STATUS, Events.STATUS_CONFIRMED)
            put(Events.HAS_ALARM, 0)
        }
        val uri = runCatching { resolver.insert(Events.CONTENT_URI, values) }.getOrNull() ?: return null
        return runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0 }
    }

    override fun update(calendarId: Long, eventId: Long, draft: EventDraft): Boolean {
        if (!canWrite()) return false
        val uri = ContentUris.withAppendedId(Events.CONTENT_URI, eventId)
        return runCatching {
            resolver.update(uri, values(draft), "${Events.CALENDAR_ID} = ?", arrayOf(calendarId.toString()))
        }.getOrDefault(0) > 0
    }

    override fun delete(calendarId: Long, eventId: Long): Boolean {
        if (!canWrite()) return false
        val uri = ContentUris.withAppendedId(Events.CONTENT_URI, eventId)
        return runCatching {
            resolver.delete(uri, "${Events.CALENDAR_ID} = ?", arrayOf(calendarId.toString()))
        }.getOrDefault(0) > 0
    }

    override fun copies(calendarId: Long): List<SharedCopy> {
        if (!canRead()) return emptyList()
        val projection = arrayOf(
            Events._ID,
            Events.TITLE,
            Events.DESCRIPTION,
            Events.DTSTART,
            Events.DTEND,
            Events.ALL_DAY,
            Events.RRULE,
            Events.ORIGINAL_ID,
        )
        val selection = "${Events.CALENDAR_ID} = ? AND ${Events.DELETED} = 0 AND ${Events.DESCRIPTION} LIKE ?"
        val args = arrayOf(calendarId.toString(), "%${SharedMirror.MARKER_PREFIX}%")
        val found = ArrayList<SharedCopy>()
        resolver.query(Events.CONTENT_URI, projection, selection, args, null)?.use { c ->
            while (c.moveToNext()) {
                val description = c.getString(2).orEmpty()
                val itemId = SharedMirror.itemIdOf(description) ?: continue
                val start = c.getLong(3)
                val end = if (c.isNull(4)) start else c.getLong(4)
                val allDay = c.getInt(5) == 1
                val at = Instant.ofEpochMilli(start).atZone(if (allDay) ZoneOffset.UTC else zone)
                found += SharedCopy(
                    eventId = c.getLong(0),
                    itemId = itemId,
                    title = c.getString(1).orEmpty(),
                    description = description,
                    date = at.toLocalDate(),
                    startMin = if (allDay) null else at.hour * 60 + at.minute,
                    durationMin = ((end - start) / 60_000L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                    recurring = !c.getString(6).isNullOrBlank() || !c.getString(7).isNullOrBlank(),
                )
            }
        }
        return found
    }

    /** Shown as free time: a copy of someone else's plan does not make the person busy. */
    override fun insertCopy(calendarId: Long, draft: CopyDraft): Long? {
        if (!canWrite()) return null
        val values = copyValues(draft).apply {
            put(Events.CALENDAR_ID, calendarId)
            put(Events.STATUS, Events.STATUS_CONFIRMED)
            put(Events.HAS_ALARM, 0)
            put(Events.AVAILABILITY, Events.AVAILABILITY_FREE)
        }
        val uri = runCatching { resolver.insert(Events.CONTENT_URI, values) }.getOrNull() ?: return null
        return runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0 }
    }

    override fun updateCopy(calendarId: Long, eventId: Long, draft: CopyDraft): Boolean {
        if (!canWrite()) return false
        val uri = ContentUris.withAppendedId(Events.CONTENT_URI, eventId)
        return runCatching {
            resolver.update(uri, copyValues(draft), "${Events.CALENDAR_ID} = ?", arrayOf(calendarId.toString()))
        }.getOrDefault(0) > 0
    }

    /** Calls [onChange] on the main thread whenever any calendar on the phone changes. */
    fun observe(onChange: () -> Unit): ContentObserver {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                onChange()
            }

            override fun onChange(selfChange: Boolean, uri: Uri?) {
                onChange()
            }
        }
        resolver.registerContentObserver(Events.CONTENT_URI, true, observer)
        return observer
    }

    fun stopObserving(observer: ContentObserver) {
        runCatching { resolver.unregisterContentObserver(observer) }
    }

    /** A copy with a time is written like a jelly; one without is an all-day event (UTC days). */
    private fun copyValues(draft: CopyDraft): ContentValues {
        val startMin = draft.startMin
        if (startMin != null) {
            return values(EventDraft(draft.title, draft.description, draft.date, startMin, draft.durationMin))
        }
        return ContentValues().apply {
            put(Events.TITLE, draft.title)
            put(Events.DESCRIPTION, draft.description)
            put(Events.DTSTART, draft.date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
            put(Events.DTEND, draft.date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
            put(Events.EVENT_TIMEZONE, "UTC")
            put(Events.ALL_DAY, 1)
        }
    }

    /** The jelly's time on this phone's clock; the calendar keeps the moment and the time zone. */
    private fun values(draft: EventDraft): ContentValues {
        val zone = zone
        val start = draft.date.atTime(LocalTime.of(draft.startMin / 60, draft.startMin % 60)).atZone(zone)
        val end = start.plusMinutes(draft.durationMin.toLong())
        return ContentValues().apply {
            put(Events.TITLE, draft.title)
            put(Events.DESCRIPTION, draft.description)
            put(Events.DTSTART, start.toInstant().toEpochMilli())
            put(Events.DTEND, end.toInstant().toEpochMilli())
            put(Events.EVENT_TIMEZONE, zone.id)
            put(Events.ALL_DAY, 0)
        }
    }
}
