package io.github.ckdgus6068.jellycalendar.core

import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A calendar kept in memory, with the same promise as the phone's: only its own calendar is reachable. */
internal class FakeCalendar(val calendarId: Long = 7L) : EventCalendar, SharedCopyCalendar {
    class Row(
        val calendarId: Long,
        var title: String,
        var description: String,
        var date: LocalDate,
        var startMin: Int,
        var durationMin: Int,
        var allDay: Boolean = false,
        var recurring: Boolean = false,
        var deleted: Boolean = false,
    )

    val rows = LinkedHashMap<Long, Row>()
    var nextId = 100L
    var readOnly = false
    var inserts = 0
    var updates = 0
    var deletes = 0

    fun add(row: Row): Long {
        val id = nextId++
        rows[id] = row
        return id
    }

    fun foreign(title: String, date: LocalDate, startMin: Int, durationMin: Int = 60, description: String = "") =
        add(Row(calendarId, title, description, date, startMin, durationMin))

    fun live(): Map<Long, Row> = rows.filter { !it.value.deleted && it.value.calendarId == calendarId }

    override fun events(calendarId: Long, from: LocalDate, to: LocalDate): List<RemoteEvent> =
        rows.filter { (_, r) ->
            r.calendarId == calendarId && !r.deleted && !r.date.isBefore(from) && !r.date.isAfter(to)
        }.map { (id, r) ->
            val (note, marker) = MarkerCodec.parse(r.description)
            RemoteEvent(id, r.title, note, marker, r.date, r.startMin, r.durationMin, r.allDay, recurring = r.recurring)
        }

    override fun alive(calendarId: Long, eventIds: Collection<Long>): Set<Long> =
        eventIds.filter { id -> rows[id]?.let { it.calendarId == calendarId && !it.deleted } == true }.toSet()

    override fun insert(calendarId: Long, draft: EventDraft): Long? {
        if (readOnly) return null
        inserts++
        return add(Row(calendarId, draft.title, draft.description, draft.date, draft.startMin, draft.durationMin))
    }

    override fun update(calendarId: Long, eventId: Long, draft: EventDraft): Boolean {
        val row = rows[eventId]?.takeIf { it.calendarId == calendarId && !it.deleted } ?: return false
        if (readOnly) return false
        updates++
        row.title = draft.title
        row.description = draft.description
        row.date = draft.date
        row.startMin = draft.startMin
        row.durationMin = draft.durationMin
        return true
    }

    override fun delete(calendarId: Long, eventId: Long): Boolean {
        val row = rows[eventId]?.takeIf { it.calendarId == calendarId && !it.deleted } ?: return false
        if (readOnly) return false
        deletes++
        row.deleted = true
        return true
    }

    override fun copies(calendarId: Long): List<SharedCopy> =
        rows.filter { (_, r) -> r.calendarId == calendarId && !r.deleted }.mapNotNull { (id, r) ->
            val itemId = SharedMirror.itemIdOf(r.description) ?: return@mapNotNull null
            SharedCopy(id, itemId, r.title, r.description, r.date, r.startMin.takeUnless { r.allDay }, r.durationMin, r.recurring)
        }

    override fun insertCopy(calendarId: Long, draft: CopyDraft): Long? {
        if (readOnly) return null
        inserts++
        return add(
            Row(calendarId, draft.title, draft.description, draft.date, draft.startMin ?: 0, draft.durationMin, allDay = draft.startMin == null),
        )
    }

    override fun updateCopy(calendarId: Long, eventId: Long, draft: CopyDraft): Boolean {
        val row = rows[eventId]?.takeIf { it.calendarId == calendarId && !it.deleted } ?: return false
        if (readOnly) return false
        updates++
        row.title = draft.title
        row.description = draft.description
        row.date = draft.date
        row.startMin = draft.startMin ?: 0
        row.durationMin = draft.durationMin
        row.allDay = draft.startMin == null
        row.recurring = false
        return true
    }
}

class CalendarMirrorTest {

    private val today = LocalDate.of(2026, 12, 9)
    private var now = LocalDateTime.of(2026, 12, 9, 9, 0)
    private var counter = 0

    private fun store(vararg jellies: Jelly, includeRoutines: Boolean = false): JellyStore = JellyStore(
        AppData(
            jellies = jellies.toList(),
            calendar = CalendarSyncState(enabled = true, calendarId = 7L, includeRoutineJellies = includeRoutines),
        ),
        clock = { now },
        idFactory = { "new${counter++}" },
    )

    private fun jelly(id: String, title: String, date: LocalDate? = today, start: Int? = 600, duration: Int = 60) =
        Jelly(id = id, title = title, date = date, startMin = start, durationMin = duration, carryOver = true)

    private fun JellyStore.jelly(id: String) = current.jelly(id)

    @Test
    fun sendsScheduledJelliesOnceAndThenStaysQuiet() {
        val store = store(jelly("a", "미용실"), jelly("tray", "언젠가", date = null, start = null))
        val calendar = FakeCalendar()

        val first = CalendarMirror.sync(store, calendar)
        assertEquals(1, first.pushed)
        assertEquals(1, calendar.inserts)
        val row = calendar.live().values.single()
        assertEquals("미용실", row.title)
        assertEquals(today, row.date)
        assertEquals(600, row.startMin)
        assertEquals("a", MarkerCodec.parse(row.description).second?.jellyId)
        assertEquals(1, store.current.calendar.links.size)

        // Nothing changed: nothing is written, however often it runs (no loop).
        repeat(3) { assertEquals("바뀐 게 없어요", CalendarMirror.sync(store, calendar).summary()) }
        assertEquals(1, calendar.inserts)
        assertEquals(0, calendar.updates)
    }

    @Test
    fun anEditInTheAppUpdatesTheEventExactlyOnce() {
        val store = store(jelly("a", "미용실"))
        val calendar = FakeCalendar()
        CalendarMirror.sync(store, calendar)

        store.move("a", today.plusDays(1), 14 * 60)
        store.resize("a", 90)
        assertEquals(1, CalendarMirror.sync(store, calendar).pushed)
        assertEquals(0, CalendarMirror.sync(store, calendar).pushed)
        assertEquals(1, calendar.updates)
        val row = calendar.live().values.single()
        assertEquals(today.plusDays(1), row.date)
        assertEquals(14 * 60, row.startMin)
        assertEquals(90, row.durationMin)
    }

    @Test
    fun doneAndPinnedTravelInTheMarker() {
        val store = store(jelly("a", "운동"))
        val calendar = FakeCalendar()
        CalendarMirror.sync(store, calendar)
        store.toggleDone("a")
        store.setPinned("a", true)
        CalendarMirror.sync(store, calendar)
        val marker = MarkerCodec.parse(calendar.live().values.single().description).second
        assertEquals("DONE", marker?.statusName)
        assertEquals(true, marker?.pinned)
        // Read back, the event agrees with the jelly: nothing more to do.
        CalendarMirror.sync(store, calendar)
        assertEquals(1, calendar.updates)
    }

    @Test
    fun deletingAJellyDeletesItsEvent() {
        val store = store(jelly("a", "미용실"))
        val calendar = FakeCalendar()
        CalendarMirror.sync(store, calendar)
        store.deleteJelly("a")
        val result = CalendarMirror.sync(store, calendar)
        assertEquals(1, result.deletedRemote)
        assertTrue(calendar.live().isEmpty())
        assertTrue(store.current.calendar.links.isEmpty())
    }

    @Test
    fun anEventAddedElsewhereBecomesAJellyAndFollowsTheCalendar() {
        val store = store()
        val calendar = FakeCalendar()
        val id = calendar.foreign("치과", today.plusDays(2), 15 * 60, description = "스케일링")

        val taken = CalendarMirror.sync(store, calendar)
        assertEquals(1, taken.pulled)
        val jelly = store.current.jellies.single()
        assertEquals("치과", jelly.title)
        assertEquals(today.plusDays(2), jelly.date)
        assertEquals(15 * 60, jelly.startMin)
        assertEquals("스케일링", jelly.note)
        assertEquals(false, jelly.carryOver)
        assertEquals(CalendarLink.ORIGIN_CALENDAR, store.current.calendar.links.single().origin)
        // Taking it in writes nothing back.
        assertEquals(0, calendar.updates + calendar.inserts)

        // Moved in the calendar: the jelly moves.
        calendar.rows[id]!!.startMin = 16 * 60
        assertEquals(1, CalendarMirror.sync(store, calendar).pulled)
        assertEquals(16 * 60, store.jelly(jelly.id)?.startMin)
        assertEquals(0, calendar.updates)

        // Deleted in the calendar: the jelly goes.
        calendar.rows[id]!!.deleted = true
        assertEquals(1, CalendarMirror.sync(store, calendar).deletedLocal)
        assertTrue(store.current.jellies.isEmpty())
        assertTrue(store.current.calendar.links.isEmpty())
    }

    @Test
    fun pastRepeatingAndAllDayEventsAreLeftAlone() {
        val store = store()
        val calendar = FakeCalendar()
        calendar.foreign("지난 회의", today.minusDays(3), 600)
        calendar.add(FakeCalendar.Row(7L, "매주 회의", "", today.plusDays(1), 600, 60, recurring = true))
        calendar.add(FakeCalendar.Row(7L, "엄마 생신", "", today.plusDays(5), 0, 1440, allDay = true))
        // Another calendar of the same phone.
        calendar.add(FakeCalendar.Row(8L, "남의 일정", "", today.plusDays(1), 600, 60))

        val result = CalendarMirror.sync(store, calendar)
        assertTrue(store.current.jellies.isEmpty())
        assertEquals(1, result.skippedRecurring)
        assertEquals(1, result.skippedAllDay)
        assertEquals("바뀐 게 없어요 (반복 일정 1개, 종일 일정 1개는 건너뜀)", result.summary())
        assertEquals(0, calendar.updates + calendar.inserts + calendar.deletes)
    }

    @Test
    fun whenBothSidesChangedTheAppWins() {
        val store = store(jelly("a", "미용실"))
        val calendar = FakeCalendar()
        CalendarMirror.sync(store, calendar)
        val id = store.current.calendar.links.single().eventId

        calendar.rows[id]!!.title = "미용실 (변경)"
        store.move("a", today, 13 * 60)
        val result = CalendarMirror.sync(store, calendar)
        assertEquals(1, result.conflicts)
        assertEquals(1, result.pushed)
        assertEquals("미용실", calendar.rows[id]!!.title)
        assertEquals(13 * 60, calendar.rows[id]!!.startMin)
        assertEquals("미용실", store.jelly("a")?.title)
    }

    @Test
    fun anEventGoneWhileTheJellyChangedIsSentAgainNotDeleted() {
        val store = store(jelly("a", "미용실"))
        val calendar = FakeCalendar()
        CalendarMirror.sync(store, calendar)
        val id = store.current.calendar.links.single().eventId

        calendar.rows[id]!!.deleted = true
        store.move("a", today, 13 * 60)
        val result = CalendarMirror.sync(store, calendar)
        assertNotNull(store.jelly("a"))
        assertEquals(1, result.pushed)
        assertEquals(13 * 60, calendar.live().values.single().startMin)
    }

    @Test
    fun aRestoredBackupFindsItsEventsByTheirMarkersInsteadOfDuplicatingThem() {
        val store = store(jelly("a", "미용실"), jelly("b", "운동", start = 7 * 60))
        val calendar = FakeCalendar()
        CalendarMirror.sync(store, calendar)
        assertEquals(2, calendar.live().size)

        // A backup without links (or a new phone): the markers tie them again.
        store.updateCalendar { it.copy(links = emptyList()) }
        CalendarMirror.sync(store, calendar)
        assertEquals(2, calendar.live().size)
        assertEquals(2, calendar.inserts)
        assertEquals(setOf("a", "b"), store.current.calendar.links.map { it.jellyId }.toSet())
    }

    @Test
    fun rowsRebuiltByThePhoneAreTiedAgainNotDeleted() {
        val store = store(jelly("a", "미용실"))
        val calendar = FakeCalendar()
        CalendarMirror.sync(store, calendar)
        val old = store.current.calendar.links.single().eventId
        // The phone dropped the row and brought the same event down under a new id.
        val row = calendar.rows[old]!!
        row.deleted = true
        val fresh = calendar.add(FakeCalendar.Row(7L, row.title, row.description, row.date, row.startMin, row.durationMin))

        val result = CalendarMirror.sync(store, calendar)
        assertEquals(0, result.deletedLocal)
        assertNotNull(store.jelly("a"))
        assertEquals(fresh, store.current.calendar.links.single().eventId)
        assertEquals(1, calendar.inserts)
    }

    @Test
    fun anEventMovedFarAwayIsNotTakenForDeleted() {
        val store = store(jelly("a", "미용실"))
        val calendar = FakeCalendar()
        CalendarMirror.sync(store, calendar)
        val id = store.current.calendar.links.single().eventId
        calendar.rows[id]!!.date = today.plusYears(3)

        val result = CalendarMirror.sync(store, calendar)
        assertEquals(0, result.deletedLocal)
        assertNotNull(store.jelly("a"))
    }

    @Test
    fun theTrayTakesComingEventsAlongButLeavesPastOnesAsARecord() {
        val store = store(jelly("soon", "미용실", date = today.plusDays(1)), jelly("past", "청소", date = today))
        val calendar = FakeCalendar()
        CalendarMirror.sync(store, calendar)

        // Put back in the tray by hand: the coming event goes.
        store.sendToTray("soon")
        // The next day comes: the unfinished jelly of today rolls into the tray, its event stays.
        now = now.plusDays(1)
        store.refresh(emptyList())
        assertNull(store.jelly("past")?.date)

        val result = CalendarMirror.sync(store, calendar)
        assertEquals(1, result.deletedRemote)
        assertEquals(listOf("청소"), calendar.live().values.map { it.title })
        assertNotNull(store.jelly("soon"))

        // Back on the calendar: sent again as a new event.
        store.move("soon", today.plusDays(3), 600)
        assertEquals(1, CalendarMirror.sync(store, calendar).pushed)
        assertEquals(setOf("청소", "미용실"), calendar.live().values.map { it.title }.toSet())
    }

    @Test
    fun repeatingJelliesStayHomeUnlessAskedFor() {
        val routineDay = jelly("r", "출근").copy(routineId = "work")
        val calendar = FakeCalendar()
        CalendarMirror.sync(store(routineDay), calendar)
        assertTrue(calendar.live().isEmpty())

        CalendarMirror.sync(store(routineDay, includeRoutines = true), calendar)
        assertEquals(1, calendar.live().size)
    }

    @Test
    fun aReadOnlyCalendarStopsTheSyncAndLeavesTheJelliesAlone() {
        val store = store(jelly("a", "미용실"))
        val calendar = FakeCalendar().apply { readOnly = true }
        val before = store.current.jellies
        val result = CalendarMirror.sync(store, calendar)
        assertEquals(SyncResult.CANNOT_WRITE, result.error)
        assertEquals("동기화 실패: 이 캘린더에는 쓸 수 없어요", result.summary())
        assertEquals(before, store.current.jellies)
        assertTrue(store.current.calendar.links.isEmpty())
    }

    @Test
    fun turnedOffNothingHappens() {
        val store = store(jelly("a", "미용실"))
        store.updateCalendar { it.copy(enabled = false) }
        val calendar = FakeCalendar()
        assertEquals(SyncResult(), CalendarMirror.sync(store, calendar))
        assertTrue(calendar.rows.isEmpty())
    }

    @Test
    fun removingSentEventsKeepsTheOnesTakenIn() {
        val store = store(jelly("a", "미용실"))
        val calendar = FakeCalendar()
        calendar.foreign("치과", today.plusDays(1), 900)
        CalendarMirror.sync(store, calendar)
        assertEquals(2, store.current.calendar.links.size)

        store.updateCalendar { it.copy(enabled = false) }
        assertEquals(1, CalendarMirror.removeSent(store, calendar))
        assertEquals(listOf("치과"), calendar.live().values.map { it.title })
        assertTrue(store.current.calendar.links.isEmpty())
        assertEquals(2, store.current.jellies.size)
    }

    @Test
    fun anEventWithTheSameTitleAndTimeIsTiedNotCopied() {
        val store = store(jelly("a", "미용실", date = today.plusDays(1)))
        val calendar = FakeCalendar()
        calendar.foreign("미용실", today.plusDays(1), 600)
        CalendarMirror.sync(store, calendar)
        assertEquals(1, calendar.live().size)
        assertEquals(1, store.current.jellies.size)
        assertEquals(0, calendar.inserts)
    }

    @Test
    fun afterARestoreEventsTakenInEarlierAreTiedAgainEvenInThePast() {
        val store = store()
        val calendar = FakeCalendar()
        calendar.foreign("치과", today.plusDays(1), 900)
        CalendarMirror.sync(store, calendar)
        // A week later the appointment is past, and a backup without links is restored.
        now = now.plusDays(7)
        store.updateCalendar { it.copy(links = emptyList()) }
        CalendarMirror.sync(store, calendar)
        assertEquals(1, calendar.live().size)
        assertEquals(0, calendar.inserts)
        assertEquals(1, store.current.calendar.links.size)
    }

    @Test
    fun theFirstSyncStartsWithTheJelliesNearestToday() {
        val many = (0 until CalendarMirror.FIRST_PUSH_LIMIT + 20).map { i ->
            jelly("j$i", "일 $i", date = today.plusDays(i.toLong()))
        }
        val store = store(*many.toTypedArray())
        val calendar = FakeCalendar()
        assertEquals(CalendarMirror.FIRST_PUSH_LIMIT, CalendarMirror.sync(store, calendar).pushed)
        assertEquals(20, CalendarMirror.sync(store, calendar).pushed)
    }

    @Test
    fun markersSurviveNotesSeparatorsAndTheWebPagesLineBreaks() {
        val jelly = jelly("id;with=odd&chars", "메모 있는 젤리").copy(note = "첫 줄\n둘째 줄  ", flavor = 4)
        val description = MarkerCodec.encode(jelly)
        assertTrue(description.startsWith("첫 줄\n둘째 줄\n\n#jelly v1 id="))
        val (note, marker) = MarkerCodec.parse(description)
        assertEquals("첫 줄\n둘째 줄", note)
        assertEquals("id;with=odd&chars", marker?.jellyId)
        assertEquals(4, marker?.flavor)

        val fromWeb = MarkerCodec.parse("첫 줄<br>둘째 줄<br><br>#jelly v1 id=abc; flavor=2; status=DONE; pinned=1")
        assertEquals("첫 줄\n둘째 줄", fromWeb.first)
        assertEquals(JellyMarker("abc", 2, "DONE", pinned = true), fromWeb.second)

        assertEquals("그냥 메모" to null, MarkerCodec.parse("그냥 메모"))
        assertEquals("" to null, MarkerCodec.parse(null))
        // A marker without an id is just words.
        assertNull(MarkerCodec.parse("#jelly v1 flavor=2").second)
    }

    @Test
    fun backupsKeepTheCalendarAndOldBackupsStillLoad() {
        val data = AppData(
            calendar = CalendarSyncState(
                enabled = true,
                calendarId = 7L,
                calendarName = "젤리",
                links = listOf(CalendarLink("a", 101L, CalendarLink.ORIGIN_APP, "h1", "h2", 5L)),
            ),
        )
        assertEquals(data, JellyCodec.decode(JellyCodec.encode(data)))
        val old = JellyCodec.decode("""{"version":1,"jellies":[]}""")
        assertEquals(CalendarSyncState(), old.calendar)
    }
}
