package io.github.ckdgus6068.jellycalendar.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json

/**
 * The single source of truth for the calendar. The UI observes [data]; the Android layer
 * persists every new value and feeds in the system's next alarm.
 */
/** What just happened to the golden jelly: found for the first time on this phone, or once more. */
data class GoldenNews(val find: GoldenFind, val first: Boolean)

class JellyStore(
    initial: AppData,
    private val clock: () -> LocalDateTime = { LocalDateTime.now() },
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
) {
    private val state = MutableStateFlow(initial)
    val data: StateFlow<AppData> = state.asStateFlow()

    private val next = MutableStateFlow<NextAlarm?>(null)
    val nextAlarm: StateFlow<NextAlarm?> = next.asStateFlow()

    private val golden = MutableStateFlow<GoldenNews?>(null)

    /** Set when a jelly has just turned to gold, until the screen has celebrated it. */
    val goldenNews: StateFlow<GoldenNews?> = golden.asStateFlow()

    private var undoSnapshot: AppData? = null
    private val canUndoState = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = canUndoState.asStateFlow()

    val current: AppData get() = state.value

    fun now(): LocalDateTime = clock()
    fun today(): LocalDate = clock().toLocalDate()
    internal fun nowMillis(): Long = clock().atZone(zone()).toInstant().toEpochMilli()

    fun newId(): String = idFactory()

    private fun mutate(transform: (AppData) -> AppData) = state.update(transform)

    private fun mutateWithUndo(transform: (AppData) -> AppData) {
        val before = state.value
        mutate(transform)
        if (state.value != before) {
            undoSnapshot = before
            canUndoState.value = true
        }
    }

    /**
     * Turns the jelly [jellyId] to gold when it is one of this phone's (a shared jelly only glitters
     * on the shared page). The first time on this phone, a golden code is written down.
     */
    fun makeGolden(jellyId: String?, code: () -> String = ::newGoldenCode): GoldenFind {
        var news: GoldenNews? = null
        state.update { data ->
            val known = data.golden
            val find = known ?: GoldenFind(code(), nowMillis())
            news = GoldenNews(find, first = known == null)
            val jellies = data.jellies.map {
                // A day of a repeating jelly keeps its gold when the repeat is changed later.
                if (it.id == jellyId) it.copy(flavor = GOLDEN_FLAVOR, detached = it.detached || it.routineId != null) else it
            }
            data.copy(golden = find, jellies = jellies)
        }
        golden.value = news
        return news!!.find
    }

    fun dismissGoldenNews() {
        golden.value = null
    }

    fun undo(): Boolean {
        val snapshot = undoSnapshot ?: return false
        state.value = snapshot
        undoSnapshot = null
        canUndoState.value = false
        return true
    }

    fun seedIfNeeded(factory: (today: LocalDate, id: String) -> Routine) {
        if (current.seeded) return
        val routine = factory(today(), newId())
        mutate { Planner.seed(it, routine) }
    }

    /** Lays routines down, rolls missed jellies into the tray and tidies old records. */
    fun refresh(visible: Collection<LocalDate>) {
        val today = today()
        val millis = nowMillis()
        mutate { Planner.refresh(it, visible, today, millis, idFactory) }
    }

    fun observeAlarm(alarm: NextAlarm?) {
        next.value = alarm
        val now = now()
        mutate { WakeLogic.observe(it, alarm, now) }
    }

    fun move(id: String, date: LocalDate, startMin: Int) = mutate { Planner.move(it, id, date, startMin) }

    /** Like [move], but [undo] can take it back. For moves the user is told about, e.g. onto another day. */
    fun moveUndoable(id: String, date: LocalDate, startMin: Int) = mutateWithUndo { Planner.move(it, id, date, startMin) }

    fun sendToTray(id: String) = mutateWithUndo { Planner.move(it, id, null, null) }

    fun resize(id: String, durationMin: Int) = mutate { Planner.resize(it, id, durationMin) }

    fun toggleDone(id: String) {
        val now = now()
        val millis = nowMillis()
        mutate { Planner.toggleDone(it, id, now, millis) }
    }

    fun saveJelly(jelly: Jelly) = mutate { Planner.upsertJelly(it, jelly) }

    fun setPinned(id: String, pinned: Boolean) = mutate { Planner.setPinned(it, id, pinned) }

    fun newJelly(
        title: String,
        flavor: Int,
        durationMin: Int,
        date: LocalDate?,
        startMin: Int?,
        carryOver: Boolean = true,
        note: String = "",
        pinned: Boolean = false,
    ): Jelly {
        val jelly = Jelly(
            id = newId(),
            title = title,
            flavor = flavor,
            durationMin = durationMin,
            date = date?.takeIf { startMin != null },
            startMin = startMin?.takeIf { date != null },
            carryOver = carryOver,
            note = note,
            createdAt = nowMillis(),
            pinned = pinned && date != null && startMin != null,
        )
        mutate { Planner.upsertJelly(it, jelly) }
        return jelly
    }

    fun deleteJelly(id: String) = mutateWithUndo { Planner.deleteJelly(it, id) }

    fun clearTray() = mutateWithUndo { Planner.clearTray(it) }

    fun saveRoutine(routine: Routine, visible: Collection<LocalDate>, linkJellyId: String? = null) {
        val today = today()
        val millis = nowMillis()
        mutate { data ->
            var result = Planner.saveRoutine(data, routine, today)
            if (linkJellyId != null) result = Planner.linkToRoutine(result, linkJellyId, routine)
            Planner.refresh(result, visible, today, millis, idFactory)
        }
    }

    /** Lays down the shifts of [pattern] as repeating jellies, its first day being [firstDay]. Undoable. */
    fun addShiftPattern(pattern: ShiftPatterns.Pattern, firstDay: LocalDate, visible: Collection<LocalDate>) {
        val today = today()
        val millis = nowMillis()
        mutateWithUndo { data ->
            var result = data
            for (routine in ShiftPatterns.routines(pattern, firstDay, today, idFactory)) {
                result = Planner.saveRoutine(result, routine, today)
            }
            Planner.refresh(result, visible, today, millis, idFactory)
        }
    }

    /** Deletes a routine and its untouched future days; [alsoJellyId] is removed in the same undoable step. */
    fun deleteRoutine(routineId: String, alsoJellyId: String? = null) {
        val today = today()
        mutateWithUndo { data ->
            val result = Planner.deleteRoutine(data, routineId, today)
            if (alsoJellyId != null) Planner.deleteJelly(result, alsoJellyId) else result
        }
    }

    fun updateSettings(transform: (Settings) -> Settings) {
        val today = today()
        mutate { data ->
            val updated = data.copy(settings = transform(data.settings))
            if (updated.settings.wakeGapMin != data.settings.wakeGapMin ||
                updated.settings.followAlarm != data.settings.followAlarm
            ) {
                WakeLogic.realignAll(updated, today)
            } else {
                updated
            }
        }
    }

    /** Calendar mirroring: turned on or off, another calendar picked. Not undoable. */
    fun updateCalendar(transform: (CalendarSyncState) -> CalendarSyncState) =
        mutate { it.copy(calendar = transform(it.calendar)) }

    /** Notes how the last calendar sync went; the time only when it worked. */
    fun recordCalendarSync(result: SyncResult) {
        val millis = nowMillis()
        mutate { data ->
            if (!data.calendar.enabled) {
                data
            } else {
                val calendar = data.calendar
                data.copy(
                    calendar = calendar.copy(
                        lastSyncAt = if (result.ok) millis else calendar.lastSyncAt,
                        lastSyncSummary = result.summary(),
                    ),
                )
            }
        }
    }

    /**
     * The shared page's [answer] to [plan] ([SharedPush.confirm]) over the latest data. With
     * [noted], also the line under "지금 올리기"; a request that only asked for the list of shared
     * calendars leaves that line as it was. Not undoable.
     */
    fun recordSharedPush(plan: SharedPlan, answer: PushAnswer, noted: Boolean = true) {
        val millis = nowMillis()
        mutate { data ->
            val next = SharedPush.confirm(data, plan, answer, millis)
            if (!noted) {
                next
            } else {
                next.copy(calendar = next.calendar.copy(shareLastAt = millis, shareLastSummary = SharedPush.summary(plan, answer)))
            }
        }
    }

    /** The line under "지금 올리기" when nothing was sent (nothing to put up, the page not there). */
    fun noteSharedPush(text: String) {
        val millis = nowMillis()
        updateCalendar { it.copy(shareLastAt = millis, shareLastSummary = text) }
    }

    /**
     * For [CalendarMirror]: one step over the latest data, run again if something else changed it
     * meanwhile, so an edit made during a sync is never lost. Not undoable.
     */
    internal fun mirror(transform: (AppData) -> AppData) = mutate(transform)

    fun markAlarmRequested(date: LocalDate, minute: Int) {
        val millis = nowMillis()
        mutate { it.copy(lastAlarmRequest = AlarmRequest(date, minute, millis)) }
    }

    /** Replaces everything, e.g. after importing a backup. The previous state can be restored with [undo]. */
    fun replaceAll(data: AppData) = mutateWithUndo { data }
}

object JellyCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        coerceInputValues = true
    }

    fun encode(data: AppData): String = json.encodeToString(AppData.serializer(), data)

    fun decode(text: String): AppData = json.decodeFromString(AppData.serializer(), text)
}
