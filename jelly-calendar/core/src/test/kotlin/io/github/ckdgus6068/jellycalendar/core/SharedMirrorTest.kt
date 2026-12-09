package io.github.ckdgus6068.jellycalendar.core

import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedMirrorTest {

    private val today = LocalDate.of(2026, 12, 9)
    private val now = LocalDateTime.of(2026, 12, 9, 9, 0)

    private fun state(on: Boolean = true) =
        CalendarSyncState(enabled = true, calendarId = 7L, mirrorShared = on)

    private fun item(id: String, title: String, date: LocalDate = today, start: Int? = 600, duration: Int = 60, done: Boolean = false) =
        SharedItem("space1:$id", title, date, start, duration, done)

    private fun copies(calendar: FakeCalendar) = calendar.live().values.filter { SharedMirror.itemIdOf(it.description) != null }

    @Test
    fun readsThePageListAndDropsWhatItCannotUse() {
        val items = SharedMirror.parse(
            """
            {"items":[
              {"id":"s:a","title":" 저녁 약속 ","date":"2026-12-10","start":1140,"duration":90,"done":false,"extra":1},
              {"id":"s:b","title":"하루 종일","date":"2026-12-11","start":null,"duration":30,"done":true},
              {"id":"s:c","title":"날짜 없음","date":"","start":600},
              {"id":"","title":"아이디 없음","date":"2026-12-11"},
              {"id":"s:d","title":"   ","date":"2026-12-11"},
              {"id":"s:e","title":"이상한 시간","date":"2026-12-12","start":5000,"duration":99999}
            ],"v":1}
            """.trimIndent(),
        )
        assertNotNull(items)
        assertEquals(listOf("s:a", "s:b", "s:e"), items.map { it.id })
        assertEquals("저녁 약속", items[0].title)
        assertEquals(1140, items[0].startMin)
        assertNull(items[1].startMin)
        assertTrue(items[1].done)
        assertNull(items[2].startMin)
        assertEquals(24 * 60, items[2].durationMin)
        assertFalse(items[0].ownPush)
        // What this account put up through the app is marked by the page (an older page leaves it out).
        val own = SharedMirror.parse("""{"items":[{"id":"s:j1","title":"저녁","date":"2026-12-10","mine":true}]}""")
        assertTrue(own!!.single().ownPush)
        assertNull(SharedMirror.parse("not json"))
        assertNull(SharedMirror.parse("[1,2,3]"))
        assertEquals(emptyList(), SharedMirror.parse("{}"))
    }

    @Test
    fun offTouchesNothing() {
        val calendar = FakeCalendar()
        val result = SharedMirror.reconcile(state(on = false), listOf(item("a", "저녁")), calendar, today)
        assertEquals(SharedResult(), result)
        assertEquals(0, calendar.inserts + calendar.updates + calendar.deletes)
        assertTrue(calendar.rows.isEmpty())
    }

    @Test
    fun writesReadOnlyCopiesThatAreNeverTakenIn() {
        val calendar = FakeCalendar()
        val result = SharedMirror.reconcile(state(), listOf(item("a", "저녁 약속"), item("b", "장보기", start = null)), calendar, today)
        assertEquals(2, result.written)
        val rows = copies(calendar).sortedBy { it.title }
        assertEquals(listOf("공유 · 장보기", "공유 · 저녁 약속"), rows.map { it.title })
        assertTrue(rows.all { MarkerCodec.parse(it.description).second?.shared == true })
        // No time set: an all-day copy.
        assertTrue(rows[0].allDay)

        // The mirror of the app's own jellies leaves them alone: no jelly, nothing counted as skipped.
        val store = JellyStore(AppData(calendar = state()), clock = { now })
        val sync = CalendarMirror.sync(store, calendar)
        assertEquals("바뀐 게 없어요", sync.summary())
        assertTrue(store.current.jellies.isEmpty())
        assertTrue(store.current.calendar.links.isEmpty())
    }

    @Test
    fun theSameListWritesNothingTheSecondTime() {
        val calendar = FakeCalendar()
        val items = listOf(item("a", "저녁 약속"), item("b", "장보기", start = null))
        SharedMirror.reconcile(state(), items, calendar, today)
        val writes = calendar.inserts + calendar.updates + calendar.deletes
        repeat(3) { assertEquals(SharedResult(), SharedMirror.reconcile(state(), items, calendar, today)) }
        assertEquals(writes, calendar.inserts + calendar.updates + calendar.deletes)
    }

    @Test
    fun followsChangesAndDeletionsOfTheSharedCalendarOnly() {
        val calendar = FakeCalendar()
        val foreign = calendar.foreign("회의", today, 600)
        val store = JellyStore(
            AppData(
                jellies = listOf(Jelly(id = "mine", title = "운동", date = today, startMin = 420, durationMin = 60)),
                calendar = state(),
            ),
            clock = { now },
        )
        CalendarMirror.sync(store, calendar)
        SharedMirror.reconcile(state(), listOf(item("a", "저녁 약속"), item("b", "장보기")), calendar, today)

        val changed = SharedMirror.reconcile(
            state(),
            listOf(item("a", "저녁 약속 (장소 변경)", start = 1200, done = true)),
            calendar,
            today,
        )
        assertEquals(SharedResult(written = 1, deleted = 1), changed)
        val copy = copies(calendar).single()
        assertEquals("공유 · 저녁 약속 (장소 변경)", copy.title)
        assertEquals(1200, copy.startMin)
        assertEquals("DONE", MarkerCodec.parse(copy.description).second?.statusName)
        // Someone's event and the app's own jelly are still there.
        assertTrue(calendar.live().containsKey(foreign))
        assertTrue(calendar.live().values.any { it.title == "운동" })

        // An empty list (every shared jelly gone) deletes the copies, and only them.
        assertEquals(SharedResult(deleted = 1), SharedMirror.reconcile(state(), emptyList(), calendar, today))
        assertTrue(copies(calendar).isEmpty())
        assertEquals(setOf("회의", "운동"), calendar.live().values.map { it.title }.toSet())
    }

    @Test
    fun anEditInTheCalendarIsPutBack() {
        val calendar = FakeCalendar()
        val items = listOf(item("a", "저녁 약속"))
        SharedMirror.reconcile(state(), items, calendar, today)
        val (id, row) = calendar.live().entries.single().toPair()
        row.title = "제목을 바꿔 봄"
        row.startMin = 900

        assertEquals(SharedResult(written = 1), SharedMirror.reconcile(state(), items, calendar, today))
        assertEquals("공유 · 저녁 약속", calendar.rows.getValue(id).title)
        assertEquals(600, calendar.rows.getValue(id).startMin)
    }

    @Test
    fun theCalendarsOwnRewritingDoesNotStartALoop() {
        val calendar = FakeCalendar()
        val items = listOf(item("a", "저녁   약속"), item("b", "장보기", start = null))
        SharedMirror.reconcile(state(), items, calendar, today)
        assertEquals(listOf("공유 · 장보기", "공유 · 저녁 약속"), copies(calendar).map { it.title }.sorted())
        // As Google's sync may hand a copy back: line breaks as <br>, spacing changed.
        for (row in calendar.live().values) {
            row.description = row.description.replace("\n", "<br>")
            row.title = row.title + " "
        }
        repeat(2) { assertEquals(SharedResult(), SharedMirror.reconcile(state(), items, calendar, today)) }
    }

    @Test
    fun keepsOneCopyPerJellyAndRewritesARepeatingOne() {
        val calendar = FakeCalendar()
        val items = listOf(item("a", "저녁 약속"), item("b", "장보기"))
        SharedMirror.reconcile(state(), items, calendar, today)
        // A second copy of "a" (another phone, a restored calendar), and "b" made repeating.
        val draft = SharedMirror.draft(items[0])
        calendar.add(FakeCalendar.Row(7L, draft.title, draft.description, draft.date, 600, 60))
        val b = calendar.live().entries.first { it.value.title == "공유 · 장보기" }
        b.value.recurring = true

        val result = SharedMirror.reconcile(state(), items, calendar, today)
        assertEquals(SharedResult(written = 1, deleted = 2), result)
        assertEquals(listOf("공유 · 장보기", "공유 · 저녁 약속"), copies(calendar).map { it.title }.sorted())
        assertTrue(copies(calendar).none { it.recurring })
    }

    @Test
    fun writesNewCopiesOnlyWithinTheWindowButKeepsOldOnesTrue() {
        val calendar = FakeCalendar()
        val far = today.plusDays(400)
        val old = item("old", "지난 여행", date = today.minusDays(10))
        SharedMirror.reconcile(state(), listOf(old, item("far", "먼 약속", date = far)), calendar, today)
        assertEquals(listOf("공유 · 지난 여행"), copies(calendar).map { it.title })

        // Later, the old one moved out of the window: its copy is kept and still follows it.
        val later = today.plusDays(60)
        val moved = SharedMirror.reconcile(state(), listOf(old.copy(title = "지난 여행 (사진)")), calendar, later)
        assertEquals(SharedResult(written = 1), moved)
        assertEquals("공유 · 지난 여행 (사진)", copies(calendar).single().title)
    }

    @Test
    fun aReadOnlyCalendarStopsTheRound() {
        val calendar = FakeCalendar().apply { readOnly = true }
        val result = SharedMirror.reconcile(state(), listOf(item("a", "저녁 약속")), calendar, today)
        assertTrue(result.refused)
        assertTrue(calendar.rows.isEmpty())
    }

    @Test
    fun removeAllDeletesCopiesOnly() {
        val calendar = FakeCalendar()
        calendar.foreign("회의", today, 600)
        SharedMirror.reconcile(state(), listOf(item("a", "저녁"), item("b", "장보기", start = null)), calendar, today)
        assertEquals(2, SharedMirror.removeAll(7L, calendar))
        assertEquals(listOf("회의"), calendar.live().values.map { it.title })
        assertEquals(0, SharedMirror.removeAll(-1L, calendar))
    }

    @Test
    fun theSummaryCountsCopies() {
        assertEquals(
            "보냄 1개 · 공유 사본 2개 맞춤 · 공유 사본 1개 지움",
            SyncResult(pushed = 1, sharedWritten = 2, sharedDeleted = 1).summary(),
        )
    }

    @Test
    fun anOldBackupHasTheOptionOff() {
        val data = JellyCodec.decode("""{"version":1,"jellies":[],"calendar":{"enabled":true,"calendarId":7}}""")
        assertEquals(false, data.calendar.mirrorShared)
    }
}
