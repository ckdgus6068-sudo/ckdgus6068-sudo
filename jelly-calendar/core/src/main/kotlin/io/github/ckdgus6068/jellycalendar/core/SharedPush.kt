package io.github.ckdgus6068.jellycalendar.core

import java.security.MessageDigest
import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One thing the app put up in a shared calendar: a jelly, or one day of an all-day event.
 * Kept in [CalendarSyncState.shareLinks]; only these are ever changed or deleted there.
 */
@Serializable
data class SharedLink(
    /** "jelly:<jelly id>", or "event:<calendar id>:<event id>:<yyyy-MM-dd>" for a day of an all-day event. */
    val key: String,
    /** The shared jelly's document id: made from [key] ([SharedPush.sharedIdOf]), or kept from an earlier key. */
    val sharedId: String,
    val spaceId: String = "",
    /** The fingerprint of what was last put up ([SharedPush.hashOf]); the same again sends nothing. */
    val hash: String = "",
    val allDay: Boolean = false,
    val lastSyncedAt: Long = 0L,
    /** Its day, yyyy-MM-dd. */
    val date: String = "",
    /** The title as put up (tag taken out), to find an all-day event again once the phone renumbers it. */
    val title: String = "",
    /** Deleted in the shared calendar by someone: not put up again until it changes here. */
    val gone: Boolean = false,
)

/** One request line for the shared page. */
data class SharedOp(
    val key: String,
    /** [SharedPush.UPSERT] or [SharedPush.DELETE]. */
    val op: String,
    val sharedId: String,
    /** The shared calendar; "" for the one the page picks. */
    val spaceId: String = "",
    val title: String = "",
    val date: String = "",
    /** Minutes from midnight; null for all day. */
    val start: Int? = null,
    val duration: Int = 60,
    val done: Boolean = false,
    val flavor: Int = 0,
    val note: String = "",
    /** May make the shared jelly anew; false: only change it if it is still there. */
    val create: Boolean = false,
    val hash: String = "",
    val allDay: Boolean = false,
    /** The key of the link this one takes over (an all-day event the phone renumbered). */
    val replaces: String? = null,
)

data class SharedPlan(
    /** Where new things go; "" lets the page pick (the calendar open there). */
    val spaceId: String = "",
    val ops: List<SharedOp> = emptyList(),
    /** More was left for the next round ([SharedPush.MAX_OPS] at a time). */
    val more: Boolean = false,
)

@Serializable
data class SharedSpace(val id: String, val name: String = "")

@Serializable
data class PushResult(
    val key: String = "",
    val op: String = SharedPush.UPSERT,
    val sharedId: String = "",
    val ok: Boolean = false,
    /** An update found the shared jelly deleted (by someone else) and did not make it again. */
    val gone: Boolean = false,
    /** Written on the phone and waiting for the connection; it goes up by itself. */
    val queued: Boolean = false,
    val error: String? = null,
)

/** The shared page's answer to a [SharedPlan]. */
@Serializable
data class PushAnswer(
    val v: Int = 1,
    /** The shared calendar it used. */
    val spaceId: String = "",
    val results: List<PushResult> = emptyList(),
    /** Set when nothing was done: "signed-out", "no-space", "name", "old-page", "busy". */
    val reason: String? = null,
    /** The phone's shared calendars (for picking one); null when the page could not tell. */
    val spaces: List<SharedSpace>? = null,
)

/**
 * Putting the jellies up in a shared calendar ([CalendarSyncState.shareToShared]).
 *
 * The app holds no key: it hands the shared page (which does) a list of what to write or delete,
 * and keeps a [SharedLink] for each thing written. Every round the whole list is worked out anew
 * from the jellies ([plan]), so nothing is queued that a crash or a restored backup could lose.
 *
 *  1. What is put up: jellies with a day and a time, from today on, carrying the tag (or, without
 *     the tag mode, all but repeating ones), and in tag mode the tagged all-day events of the
 *     calendar (a day off, say), one shared jelly per day. The tag is taken out of the title.
 *  2. A shared jelly's id is made from its key, so a retry, a crash or a restored backup writes the
 *     same one again, never a second one.
 *  3. Only what changed is sent ([hashOf] of what is put up). Changes made in the shared calendar
 *     are written over the next time the jelly changes here: the person's own calendar leads.
 *  4. Taken down: a jelly deleted, sent back to the tray by hand, or no longer tagged. Past days
 *     stay up, including a jelly the day's end carried into the tray.
 *  5. Something the app put up and someone deleted in the shared calendar is not put up again
 *     until it changes here (the page reports it [PushResult.gone]).
 *  6. Nothing else in the shared calendar is touched: only the ids in [CalendarSyncState.shareLinks].
 */
object SharedPush {
    const val UPSERT = "upsert"
    const val DELETE = "delete"

    /** Lines sent in one request; the rest follow right after. */
    const val MAX_OPS = 100

    /** Days of one all-day event put up at most (a long trip, a leave). */
    const val MAX_EVENT_DAYS = 31

    /** The shared page's own limits (and what its storage rules let through, once sealed). */
    const val MAX_TITLE = 80
    const val MAX_NOTE = 1000

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** "j" and 24 hex digits, from [key] alone: the same thing always gets the same shared jelly. */
    fun sharedIdOf(key: String): String = "j" + hex(key)

    fun jellyKey(jellyId: String) = "jelly:$jellyId"

    fun eventKey(calendarId: Long, eventId: Long, day: LocalDate) = "event:$calendarId:$eventId:$day"

    /** Whether [title] carries [tag] (anywhere in it). */
    fun tagged(title: String, tag: String): Boolean = tag.isNotBlank() && title.contains(tag.trim())

    /** [title] without [tag], spaces tidied. */
    fun untagged(title: String, tag: String): String {
        val t = tag.trim()
        val without = if (t.isEmpty()) title else title.replace(t, " ")
        return without.replace(SPACES, " ").trim()
    }

    /** What a jelly puts up, or null when it is not to be put up now. */
    internal fun opOf(jelly: Jelly, state: CalendarSyncState): SharedOp? {
        val date = jelly.date ?: return null
        val start = jelly.startMin ?: return null
        val isTagged = tagged(jelly.title, state.shareTag)
        if (state.shareTagOnly && !isTagged) return null
        if (!state.shareTagOnly && jelly.routineId != null && !isTagged) return null
        val title = untagged(jelly.title, state.shareTag).take(MAX_TITLE)
        if (title.isEmpty()) return null
        return withHash(
            SharedOp(
                key = jellyKey(jelly.id),
                op = UPSERT,
                sharedId = sharedIdOf(jellyKey(jelly.id)),
                title = title,
                date = date.toString(),
                start = start.coerceIn(0, Planner.MAX_DURATION - 1),
                duration = jelly.durationMin.coerceIn(Planner.MIN_DURATION, Planner.MAX_DURATION),
                done = jelly.isDone,
                flavor = jelly.flavor.coerceIn(0, 9),
                note = if (state.shareNotes) jelly.note.trim().take(MAX_NOTE) else "",
            ),
        )
    }

    /** The days an all-day event puts up, from [from] to [to]. */
    internal fun opsOf(event: RemoteEvent, calendarId: Long, state: CalendarSyncState, from: LocalDate, to: LocalDate): List<SharedOp> {
        if (!event.allDay || event.cancelled || event.recurring || event.marker != null) return emptyList()
        if (!tagged(event.title, state.shareTag)) return emptyList()
        val title = untagged(event.title, state.shareTag).take(MAX_TITLE)
        if (title.isEmpty()) return emptyList()
        val days = ((event.durationMin + DAY_MIN - 1) / DAY_MIN).coerceIn(1, MAX_EVENT_DAYS)
        return (0 until days).map { event.date.plusDays(it.toLong()) }
            .filter { !it.isBefore(from) && !it.isAfter(to) }
            .map { day ->
                val key = eventKey(calendarId, event.eventId, day)
                withHash(
                    SharedOp(
                        key = key,
                        op = UPSERT,
                        sharedId = sharedIdOf(key),
                        title = title,
                        date = day.toString(),
                        start = null,
                        duration = DAY_MIN,
                        note = if (state.shareNotes) event.note.trim().take(MAX_NOTE) else "",
                        allDay = true,
                    ),
                )
            }
    }

    /** The fingerprint of what an upsert puts up. */
    fun hashOf(op: SharedOp): String = hex(
        listOf(op.title, op.date, op.start?.toString() ?: "-", op.duration, op.done, op.flavor, op.note)
            .joinToString("\u001f"),
    )

    private fun withHash(op: SharedOp) = op.copy(hash = hashOf(op))

    /**
     * What to send now. [allDayEvents]: the calendar's events from today to the end of the sync
     * window, or null when they were not read (all-day links are then left as they are).
     */
    fun plan(data: AppData, today: LocalDate, allDayEvents: List<RemoteEvent>? = null): SharedPlan {
        val state = data.calendar
        val links = state.shareLinks
        if (!state.ready) return SharedPlan()
        if (!state.shareToShared) {
            if (!state.sharePurge) return SharedPlan()
            val ops = links.map { delete(it) }
            return SharedPlan(state.shareSpaceId, ops.take(MAX_OPS), more = ops.size > MAX_OPS)
        }
        val target = state.shareSpaceId.ifEmpty { links.firstOrNull { it.spaceId.isNotEmpty() }?.spaceId.orEmpty() }
        val to = today.plusDays(state.windowFutureDays.toLong())
        val byKey = links.associateBy { it.key }
        val handled = HashSet<String>()
        val ops = ArrayList<SharedOp>()

        fun put(wanted: SharedOp, found: SharedLink?) {
            val upcoming = !LocalDate.parse(wanted.date).isBefore(today)
            if (found == null) {
                if (upcoming) ops += wanted.copy(spaceId = target, create = true)
                return
            }
            if (target.isNotEmpty() && found.spaceId.isNotEmpty() && found.spaceId != target) {
                // Another shared calendar was picked: it moves there.
                ops += delete(found)
                if (upcoming) ops += wanted.copy(sharedId = found.sharedId, spaceId = target, create = true)
                return
            }
            val changed = wanted.hash != found.hash
            val rekey = found.key != wanted.key
            if (!changed && !rekey) return
            // Deleted there by someone: made again only once it changed here, and only for days to come.
            if (found.gone && !rekey && (!changed || !upcoming)) return
            ops += wanted.copy(
                sharedId = found.sharedId,
                spaceId = found.spaceId.ifEmpty { target },
                create = found.gone && changed && upcoming,
                replaces = found.key.takeIf { rekey },
            )
        }

        // 1. Jellies.
        for (jelly in data.jellies) {
            val key = jellyKey(jelly.id)
            val link = byKey[key]
            if (link != null) handled += key
            val wanted = opOf(jelly, state)
            when {
                wanted != null -> put(wanted, link)
                link == null -> Unit
                // The day ended unfinished and carried it into the tray: a past day, left up.
                jelly.isInTray && jelly.missedFrom != null -> Unit
                else -> ops += delete(link)
            }
        }

        // 2. Tagged all-day events (tag mode only: otherwise birthdays and holidays would all go).
        if (allDayEvents != null) {
            val wantedDays = if (state.shareTagOnly) {
                allDayEvents.flatMap { opsOf(it, state.calendarId, state, today, to) }
            } else {
                emptyList()
            }
            val wantedKeys = wantedDays.map { it.key }.toSet()
            for (wanted in wantedDays) {
                // The phone may have renumbered the event: the same day and title is the same thing.
                val found = byKey[wanted.key] ?: links.firstOrNull {
                    it.allDay && it.key !in handled && it.key !in wantedKeys && it.date == wanted.date && it.title == wanted.title
                }
                if (found != null) handled += found.key
                handled += wanted.key
                put(wanted, found)
            }
        }

        // 3. Links left over: their jelly is gone, or their all-day event is (or lost its tag).
        for (link in links) {
            if (link.key in handled) continue
            if (link.allDay) {
                if (allDayEvents == null) continue
                val day = runCatching { LocalDate.parse(link.date) }.getOrNull()
                if (day != null && (day.isBefore(today) || day.isAfter(to))) continue
            }
            ops += delete(link)
        }

        // Taking down first, then the nearest days.
        val ordered = ops.sortedWith(compareBy<SharedOp> { it.op != DELETE }.thenBy { it.date })
        return SharedPlan(target, ordered.take(MAX_OPS), more = ordered.size > MAX_OPS)
    }

    private fun delete(link: SharedLink) =
        SharedOp(key = link.key, op = DELETE, sharedId = link.sharedId, spaceId = link.spaceId, allDay = link.allDay, date = link.date)

    /** Takes in the page's [answer] to [plan]: the links of what went up or came down. */
    fun confirm(data: AppData, plan: SharedPlan, answer: PushAnswer, now: Long): AppData {
        val state = forgetLeftSpaces(data.calendar, answer.spaces)
        if (answer.reason != null) return if (state == data.calendar) data else data.copy(calendar = state)
        val links = LinkedHashMap<String, SharedLink>()
        state.shareLinks.forEach { links[it.key] = it }
        val results = answer.results.associateBy { it.key to it.op }
        var wrote = false
        // Taking down first: a move deletes the old one, then writes the new one under the same key.
        for (op in plan.ops.sortedBy { it.op != DELETE }) {
            val result = results[op.key to op.op] ?: continue
            if (op.op == DELETE) {
                // Put up by another account, or in a calendar this phone left: it cannot be taken down from here.
                if ((result.ok || result.error in UNREACHABLE) && links[op.key]?.sharedId == op.sharedId) links.remove(op.key)
                continue
            }
            if (!result.ok) continue
            val before = links[op.key] ?: op.replaces?.let { links[it] }
            op.replaces?.let { links.remove(it) }
            links[op.key] = if (result.gone) {
                (before ?: linkOf(op, answer.spaceId, now)).copy(key = op.key, hash = op.hash, gone = true, lastSyncedAt = now)
            } else {
                wrote = true
                linkOf(op, answer.spaceId, now)
            }
        }
        val pinned = state.shareSpaceId.ifEmpty { if (wrote) answer.spaceId else "" }
        val left = links.values.toList()
        return data.copy(
            calendar = state.copy(
                shareLinks = left,
                shareSpaceId = pinned,
                sharePurge = state.sharePurge && left.isNotEmpty(),
            ),
        )
    }

    /**
     * The page listed the phone's shared calendars: links into a calendar no longer among them can
     * never be changed again (the phone left it), and a picked calendar that is gone is unpicked.
     */
    private fun forgetLeftSpaces(state: CalendarSyncState, spaces: List<SharedSpace>?): CalendarSyncState {
        if (spaces == null) return state
        val ids = spaces.map { it.id }.toSet()
        val links = state.shareLinks.filter { it.spaceId.isEmpty() || it.spaceId in ids }
        val picked = state.shareSpaceId.takeIf { it in ids }.orEmpty()
        if (links.size == state.shareLinks.size && picked == state.shareSpaceId) return state
        return state.copy(shareLinks = links, shareSpaceId = picked, sharePurge = state.sharePurge && links.isNotEmpty())
    }

    private val UNREACHABLE = setOf("not-mine", "no-space")

    private fun linkOf(op: SharedOp, resolved: String, now: Long) = SharedLink(
        key = op.key,
        sharedId = op.sharedId,
        spaceId = op.spaceId.ifEmpty { resolved },
        hash = op.hash,
        allDay = op.allDay,
        lastSyncedAt = now,
        date = op.date,
        title = op.title,
    )

    /** The line under "지금 올리기". */
    fun summary(plan: SharedPlan, answer: PushAnswer): String {
        answer.reason?.let { return reasonText(it) }
        val results = answer.results.associateBy { it.key to it.op }
        var up = 0
        var down = 0
        var gone = 0
        var failed = 0
        for (op in plan.ops) {
            val r = results[op.key to op.op]
            when {
                r == null || !r.ok -> failed++
                op.op == DELETE -> down++
                r.gone -> gone++
                else -> up++
            }
        }
        val parts = ArrayList<String>()
        if (up > 0) parts += "공유 젤리에 ${up}개 올림"
        if (down > 0) parts += "지움 ${down}개"
        if (gone > 0) parts += "공유 젤리에서 지워진 ${gone}개는 다시 올리지 않음"
        if (failed > 0) parts += "못 올림 ${failed}개(다음에 다시)"
        return if (parts.isEmpty()) NOTHING else parts.joinToString(" · ")
    }

    const val NOTHING = "올릴 게 없어요"
    const val WAITING = "공유 젤리 화면이 준비되면 올라가요"
    const val NO_ANSWER = "공유 젤리 화면이 답하지 않았어요. 공유 젤리 탭을 열면 다시 올려요"

    fun reasonText(reason: String): String = when (reason) {
        "old-page" -> "공유 젤리 화면을 새로 고치면 자동으로 올라가요"
        "signed-out" -> "공유 젤리에 로그인하면 자동으로 올라가요"
        "no-space" -> "공유 젤리에서 함께 쓰는 달력을 먼저 골라 주세요"
        "name" -> "공유 젤리에서 내 이름을 먼저 정해 주세요"
        "busy" -> "공유 젤리 화면이 아직 여는 중이었어요. 잠시 뒤 다시 올려요"
        else -> "공유 젤리에 올리지 못했어요 ($reason)"
    }

    @Serializable
    private class WireOp(
        val key: String,
        val op: String,
        val sharedId: String,
        val spaceId: String,
        val title: String,
        val date: String,
        val start: Int?,
        val duration: Int,
        val done: Boolean,
        val flavor: Int,
        val note: String,
        val pinned: Boolean = false,
        val create: Boolean,
    )

    @Serializable
    private class WireRequest(val v: Int = 1, val spaceId: String, val ops: List<WireOp>)

    /** The request for `window.jellyHost.pushShared`. */
    fun encode(plan: SharedPlan): String = json.encodeToString(
        WireRequest.serializer(),
        WireRequest(
            spaceId = plan.spaceId,
            ops = plan.ops.map {
                WireOp(it.key, it.op, it.sharedId, it.spaceId, it.title, it.date, it.start, it.duration, it.done, it.flavor, it.note, create = it.create)
            },
        ),
    )

    /** The page's answer, or null when it cannot be read. */
    fun parseAnswer(text: String): PushAnswer? {
        if (text.length > 1_000_000) return null
        return runCatching { json.decodeFromString(PushAnswer.serializer(), text) }.getOrNull()
    }

    private fun hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .take(12).joinToString("") { "%02x".format(it) }

    private val SPACES = Regex("\\s+")
    private const val DAY_MIN = 24 * 60
}
