package io.github.ckdgus6068.jellycalendar.core

import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedPushTest {

    private val today = LocalDate.of(2026, 12, 9)
    private val now = 1_000L

    private fun state(tagOnly: Boolean = true, on: Boolean = true, notes: Boolean = false, links: List<SharedLink> = emptyList()) =
        CalendarSyncState(
            enabled = true,
            calendarId = 7L,
            shareToShared = on,
            shareTagOnly = tagOnly,
            shareNotes = notes,
            shareLinks = links,
        )

    private fun jelly(id: String, title: String, date: LocalDate? = today.plusDays(3), start: Int? = 19 * 60, routine: String? = null) =
        Jelly(id = id, title = title, date = date, startMin = start, durationMin = 90, flavor = 4, routineId = routine, note = "메모")

    private fun data(vararg jellies: Jelly, state: CalendarSyncState = state()) = AppData(jellies = jellies.toList(), calendar = state)

    /** The page did everything asked, in calendar "space1". */
    private fun allOk(plan: SharedPlan, gone: Set<String> = emptySet()) = PushAnswer(
        spaceId = "space1",
        results = plan.ops.map { PushResult(it.key, it.op, it.sharedId, ok = true, gone = it.key in gone && it.op == SharedPush.UPSERT) },
    )

    private fun round(data: AppData, events: List<RemoteEvent>? = null, gone: Set<String> = emptySet()): Pair<SharedPlan, AppData> {
        val plan = SharedPush.plan(data, today, events)
        return plan to SharedPush.confirm(data, plan, allOk(plan, gone), now)
    }

    private fun allDay(id: Long, title: String, date: LocalDate, days: Int = 1, marker: JellyMarker? = null) =
        RemoteEvent(id, title, "", marker, date, 0, days * 24 * 60, allDay = true)

    @Test
    fun offSendsNothing() {
        val plan = SharedPush.plan(data(jelly("a", "[공유] 저녁 약속"), state = state(on = false)), today)
        assertTrue(plan.ops.isEmpty())
        // Nor while syncing with the calendar is off.
        val off = state().copy(enabled = false)
        assertTrue(SharedPush.plan(data(jelly("a", "[공유] 저녁 약속"), state = off), today).ops.isEmpty())
    }

    @Test
    fun tagModePutsUpOnlyTaggedJelliesWithoutTheTag() {
        val plan = SharedPush.plan(data(jelly("a", "[공유]  저녁 약속"), jelly("b", "치과")), today)
        val op = plan.ops.single()
        assertEquals(SharedPush.UPSERT, op.op)
        assertEquals("jelly:a", op.key)
        assertEquals("저녁 약속", op.title)
        assertEquals(today.plusDays(3).toString(), op.date)
        assertEquals(19 * 60, op.start)
        assertEquals(90, op.duration)
        assertEquals(4, op.flavor)
        assertEquals("", op.note)
        assertTrue(op.create)
        assertEquals(SharedPush.sharedIdOf("jelly:a"), op.sharedId)
        // The tag works anywhere in the title.
        assertEquals("회사 모임", SharedPush.plan(data(jelly("c", "회사 모임 [공유]")), today).ops.single().title)
    }

    @Test
    fun allModeLeavesRepeatingJelliesOutUnlessTagged() {
        val plan = SharedPush.plan(
            data(
                jelly("a", "치과"),
                jelly("shift", "주간 근무", routine = "r1"),
                jelly("dinner", "[공유] 회식", routine = "r2"),
                state = state(tagOnly = false),
            ),
            today,
        )
        assertEquals(setOf("jelly:a", "jelly:dinner"), plan.ops.map { it.key }.toSet())
        assertEquals("회식", plan.ops.first { it.key == "jelly:dinner" }.title)
    }

    @Test
    fun pastAndTrayJelliesAreNotPutUp() {
        val plan = SharedPush.plan(
            data(
                jelly("past", "[공유] 지난 약속", date = today.minusDays(1)),
                jelly("tray", "[공유] 언젠가", date = null, start = null),
                jelly("today", "[공유] 오늘 저녁", date = today),
            ),
            today,
        )
        assertEquals(listOf("jelly:today"), plan.ops.map { it.key })
    }

    @Test
    fun sameContentSendsNothingAndAChangeUpdatesTheSameSharedJelly() {
        val (first, after) = round(data(jelly("a", "[공유] 저녁 약속")))
        assertEquals(1, first.ops.size)
        val link = after.calendar.shareLinks.single()
        assertEquals("space1", link.spaceId)
        assertEquals(SharedPush.sharedIdOf("jelly:a"), link.sharedId)
        assertTrue(SharedPush.plan(after, today).ops.isEmpty())

        val renamed = after.copy(jellies = listOf(jelly("a", "[공유] 저녁 약속 (장소 변경)")))
        val op = SharedPush.plan(renamed, today).ops.single()
        assertEquals(SharedPush.UPSERT, op.op)
        assertEquals(link.sharedId, op.sharedId)
        assertEquals("space1", op.spaceId)
        // An update never makes a new one: if it is gone there, the page says so.
        assertFalse(op.create)
    }

    @Test
    fun onlyWhatIsPutUpCountsAsAChange() {
        val (_, after) = round(data(jelly("a", "[공유] 저녁 약속")))
        val j = after.jellies.single()
        // Pinned, missed, or a note while notes are not sent: nothing to send.
        for (changed in listOf(j.copy(pinned = true), j.copy(status = JellyStatus.MISSED), j.copy(note = "다른 메모"))) {
            assertTrue(SharedPush.plan(after.copy(jellies = listOf(changed)), today).ops.isEmpty())
        }
        // Done is.
        assertEquals(true, SharedPush.plan(after.copy(jellies = listOf(j.copy(status = JellyStatus.DONE))), today).ops.single().done)
    }

    @Test
    fun aDeletedJellyIsTakenDown() {
        val (_, after) = round(data(jelly("a", "[공유] 저녁 약속")))
        val (plan, done) = round(after.copy(jellies = emptyList()))
        val op = plan.ops.single()
        assertEquals(SharedPush.DELETE, op.op)
        assertEquals(SharedPush.sharedIdOf("jelly:a"), op.sharedId)
        assertEquals("space1", op.spaceId)
        assertTrue(done.calendar.shareLinks.isEmpty())
    }

    @Test
    fun takingTheTagOffOrSendingItToTheTrayByHandTakesItDown() {
        val (_, after) = round(data(jelly("a", "[공유] 저녁 약속"), jelly("b", "[공유] 회식")))
        val plan = SharedPush.plan(
            after.copy(jellies = listOf(jelly("a", "저녁 약속"), jelly("b", "[공유] 회식", date = null, start = null))),
            today,
        )
        assertEquals(setOf("jelly:a" to SharedPush.DELETE, "jelly:b" to SharedPush.DELETE), plan.ops.map { it.key to it.op }.toSet())
    }

    @Test
    fun pastDaysStayUpEvenWhenTheDayEndCarriesTheJellyIntoTheTray() {
        val (_, after) = round(data(jelly("a", "[공유] 저녁 약속", date = today)))
        val tomorrow = today.plusDays(1)
        val carried = Planner.rollover(after, tomorrow)
        assertNull(carried.jellies.single().date)
        assertTrue(SharedPush.plan(carried, tomorrow).ops.isEmpty())
        // Nor is a past jelly that stays on its day.
        assertTrue(SharedPush.plan(after, today.plusDays(30)).ops.isEmpty())
    }

    @Test
    fun sharedIdsComeFromTheKeyAlone() {
        val id = SharedPush.sharedIdOf("jelly:a")
        assertEquals(id, SharedPush.sharedIdOf("jelly:a"))
        assertTrue(id != SharedPush.sharedIdOf("jelly:b"))
        assertTrue(Regex("[a-z0-9]{25}").matches(id))
    }

    @Test
    fun aFailureIsTriedAgainAndADeletionThereIsNotUndone() {
        val start = data(jelly("a", "[공유] 저녁 약속"), jelly("b", "[공유] 회식"))
        val plan = SharedPush.plan(start, today)
        val answer = PushAnswer(
            spaceId = "space1",
            results = listOf(
                PushResult("jelly:a", SharedPush.UPSERT, plan.ops[0].sharedId, ok = true),
                PushResult("jelly:b", SharedPush.UPSERT, plan.ops[1].sharedId, ok = false, error = "offline"),
            ),
        )
        val after = SharedPush.confirm(start, plan, answer, now)
        assertEquals(listOf("jelly:a"), after.calendar.shareLinks.map { it.key })
        assertEquals(listOf("jelly:b"), SharedPush.plan(after, today).ops.map { it.key })

        // Someone deleted "a" in the shared calendar; the next edit here finds it gone.
        val edited = after.copy(jellies = listOf(jelly("a", "[공유] 저녁 약속 7시")))
        val (_, gone) = round(edited.copy(jellies = edited.jellies.take(1)), gone = setOf("jelly:a"))
        val link = gone.calendar.shareLinks.single { it.key == "jelly:a" }
        assertTrue(link.gone)
        // Not put up again while nothing changes here...
        assertTrue(SharedPush.plan(gone, today).ops.isEmpty())
        // ...but once it does, it is made anew.
        val again = SharedPush.plan(gone.copy(jellies = listOf(jelly("a", "[공유] 저녁 약속 8시"))), today).ops.single()
        assertTrue(again.create)
        assertEquals(link.sharedId, again.sharedId)
    }

    @Test
    fun theCalendarThePagePickedIsKept() {
        val start = data(jelly("a", "[공유] 저녁 약속"))
        val plan = SharedPush.plan(start, today)
        assertEquals("", plan.spaceId)
        assertEquals("", plan.ops.single().spaceId)
        val after = SharedPush.confirm(start, plan, allOk(plan), now)
        assertEquals("space1", after.calendar.shareLinks.single().spaceId)
        assertEquals("space1", after.calendar.shareSpaceId)
        // So the copies in the phone's calendar can leave it out ("space1:<id>").
        val more = SharedPush.plan(after.copy(jellies = after.jellies + jelly("b", "[공유] 회식")), today)
        assertEquals("space1", more.spaceId)
        assertEquals("space1", more.ops.single().spaceId)
    }

    @Test
    fun sharedCopiesNeverComeBackToBePutUp() {
        val calendar = FakeCalendar()
        // A copy of someone's shared jelly, tagged, as an all-day and as a timed event.
        val items = listOf(
            SharedItem("space1:x", "[공유] 여행", today.plusDays(2), null, 60, false),
            SharedItem("space1:y", "[공유] 영화", today.plusDays(3), 1200, 120, false),
        )
        SharedMirror.reconcile(state().copy(mirrorShared = true), items, calendar, today)
        val store = JellyStore(AppData(calendar = state().copy(mirrorShared = true)), clock = { LocalDateTime.of(2026, 12, 9, 9, 0) })
        CalendarMirror.sync(store, calendar)
        assertTrue(store.current.jellies.isEmpty())
        val events = calendar.events(7L, today, today.plusDays(365))
        assertEquals(2, events.size)
        assertTrue(SharedPush.plan(store.current, today, events).ops.isEmpty())
    }

    @Test
    fun taggedAllDayEventsGoUpOnePerDay() {
        val events = listOf(
            allDay(1, "[공유] 연차", today.plusDays(5)),
            allDay(2, "생일", today.plusDays(6)),
            allDay(3, "[공유] 여행", today.minusDays(1), days = 3),
        )
        val plan = SharedPush.plan(data(), today, events)
        assertEquals(
            listOf("연차" to today.plusDays(5), "여행" to today, "여행" to today.plusDays(1)).map { (t, d) -> t to d.toString() }.toSet(),
            plan.ops.map { it.title to it.date }.toSet(),
        )
        assertTrue(plan.ops.all { it.start == null && it.duration == 24 * 60 && it.create })
        // Not in the all-of-it mode.
        assertTrue(SharedPush.plan(data(state = state(tagOnly = false)), today, events).ops.isEmpty())
    }

    @Test
    fun aRenumberedAllDayEventKeepsItsSharedJelly() {
        val day = today.plusDays(5)
        val (_, after) = round(data(), listOf(allDay(1, "[공유] 연차", day)))
        val link = after.calendar.shareLinks.single()
        // The phone rebuilt its rows: the same leave, another event number.
        val (plan, done) = round(after, listOf(allDay(42, "[공유] 연차", day)))
        val op = plan.ops.single()
        assertEquals(link.sharedId, op.sharedId)
        assertEquals(link.key, op.replaces)
        assertFalse(op.create)
        val now = done.calendar.shareLinks.single()
        assertEquals(SharedPush.eventKey(7L, 42, day), now.key)
        assertEquals(link.sharedId, now.sharedId)
        assertTrue(SharedPush.plan(done, today, listOf(allDay(42, "[공유] 연차", day))).ops.isEmpty())
    }

    @Test
    fun aDeletedAllDayEventIsTakenDownButPastOnesStay() {
        val (_, after) = round(data(), listOf(allDay(1, "[공유] 연차", today.plusDays(5)), allDay(2, "[공유] 출장", today)))
        assertEquals(2, after.calendar.shareLinks.size)
        // Not read this round: nothing is decided about them.
        assertTrue(SharedPush.plan(after, today, null).ops.isEmpty())
        // The leave was deleted; the trip is over by tomorrow and drops out of the window.
        val plan = SharedPush.plan(after, today.plusDays(1), emptyList())
        assertEquals(listOf(SharedPush.eventKey(7L, 1, today.plusDays(5))), plan.ops.map { it.key })
        assertEquals(SharedPush.DELETE, plan.ops.single().op)
    }

    @Test
    fun turningItOffWithDeleteTakesEverythingDown() {
        val (_, after) = round(data(jelly("a", "[공유] 저녁 약속"), jelly("b", "[공유] 회식")))
        val purging = after.copy(calendar = after.calendar.copy(shareToShared = false, sharePurge = true))
        assertTrue(purging.calendar.sharing)
        val (plan, done) = round(purging)
        assertEquals(2, plan.ops.count { it.op == SharedPush.DELETE })
        assertTrue(done.calendar.shareLinks.isEmpty())
        assertFalse(done.calendar.sharePurge)
        assertFalse(done.calendar.sharing)
    }

    @Test
    fun aCalendarThePhoneLeftIsForgotten() {
        val (_, after) = round(data(jelly("a", "[공유] 저녁 약속"), jelly("b", "[공유] 회식")))
        val plan = SharedPush.plan(after, today)
        val left = SharedPush.confirm(after, plan, PushAnswer(reason = "no-space", spaces = emptyList()), now)
        assertTrue(left.calendar.shareLinks.isEmpty())
        assertEquals("", left.calendar.shareSpaceId)
        // Without the list, nothing is forgotten.
        assertEquals(after, SharedPush.confirm(after, plan, PushAnswer(reason = "signed-out"), now))
    }

    @Test
    fun pickingAnotherSharedCalendarMovesThemThere() {
        val (_, after) = round(data(jelly("a", "[공유] 저녁 약속")))
        val moved = after.copy(calendar = after.calendar.copy(shareSpaceId = "space2"))
        val plan = SharedPush.plan(moved, today)
        assertEquals(listOf(SharedPush.DELETE to "space1", SharedPush.UPSERT to "space2"), plan.ops.map { it.op to it.spaceId })
        val done = SharedPush.confirm(moved, plan, allOk(plan).copy(spaceId = "space2"), now)
        assertEquals("space2", done.calendar.shareLinks.single().spaceId)
    }

    @Test
    fun notesGoOnlyWhenAskedFor() {
        val plan = SharedPush.plan(data(jelly("a", "[공유] 저녁 약속"), state = state(notes = true)), today)
        assertEquals("메모", plan.ops.single().note)
    }

    @Test
    fun theRequestAndTheAnswerReadAsThePageWritesThem() {
        val plan = SharedPush.plan(data(), today, listOf(allDay(1, "[공유] 연차", today.plusDays(5))))
        val text = SharedPush.encode(plan)
        assertTrue(text.contains("\"start\":null"))
        assertTrue(text.contains("\"create\":true"))
        assertTrue(text.contains("\"pinned\":false"))
        assertTrue(!text.contains("hash"))
        val answer = SharedPush.parseAnswer(
            """{"v":1,"spaceId":"s1","results":[{"key":"k","op":"upsert","sharedId":"j1","ok":true,"error":null,"extra":1}],"reason":null,"spaces":[{"id":"s1","name":"우리"}]}""",
        )
        assertNotNull(answer)
        assertEquals("s1", answer.spaceId)
        assertTrue(answer.results.single().ok)
        assertEquals("우리", answer.spaces?.single()?.name)
        assertNull(SharedPush.parseAnswer("nope"))
        assertEquals("공유 젤리에서 내 이름을 먼저 정해 주세요", SharedPush.summary(plan, PushAnswer(reason = "name")))
        assertEquals("공유 젤리에 1개 올림", SharedPush.summary(plan, allOk(plan)))
    }

    @Test
    fun theStoreKeepsTheAnswerAndTheLineUnderTheButton() {
        val clock = LocalDateTime.of(2026, 12, 9, 9, 0)
        val store = JellyStore(data(jelly("a", "[공유] 저녁 약속")), clock = { clock }, idFactory = { "n" })
        val plan = SharedPush.plan(store.current, today)
        store.recordSharedPush(plan, allOk(plan))
        val after = store.current.calendar
        assertEquals("jelly:a", after.shareLinks.single().key)
        assertEquals("space1", after.shareSpaceId)
        assertEquals("공유 젤리에 1개 올림", after.shareLastSummary)
        assertTrue(after.shareLastAt > 0L)
        // Only asking for the list of calendars leaves the line as it was.
        store.recordSharedPush(SharedPlan(), PushAnswer(spaceId = "space1", spaces = listOf(SharedSpace("space1", "우리"))), noted = false)
        assertEquals("공유 젤리에 1개 올림", store.current.calendar.shareLastSummary)
        assertEquals(1, store.current.calendar.shareLinks.size)
        store.noteSharedPush(SharedPush.WAITING)
        assertEquals(SharedPush.WAITING, store.current.calendar.shareLastSummary)
        // The page still opening is said as such, not as a failure.
        assertEquals("공유 젤리 화면이 아직 여는 중이었어요. 잠시 뒤 다시 올려요", SharedPush.reasonText("busy"))
    }

    @Test
    fun anOldBackupLoadsWithItOff() {
        val data = JellyCodec.decode("""{"version":1,"jellies":[],"calendar":{"enabled":true,"calendarId":7,"mirrorShared":true}}""")
        assertFalse(data.calendar.shareToShared)
        assertTrue(data.calendar.shareTagOnly)
        assertEquals("[공유]", data.calendar.shareTag)
        assertTrue(data.calendar.shareLinks.isEmpty())
        assertEquals(data, JellyCodec.decode(JellyCodec.encode(data)))
    }
}
