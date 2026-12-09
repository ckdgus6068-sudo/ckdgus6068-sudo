package io.github.ckdgus6068.jellycalendar.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ckdgus6068.jellycalendar.core.CalendarChoice
import io.github.ckdgus6068.jellycalendar.core.CalendarLink
import io.github.ckdgus6068.jellycalendar.core.CalendarSyncState
import io.github.ckdgus6068.jellycalendar.ui.CalendarHost
import io.github.ckdgus6068.jellycalendar.ui.common.JellyButton
import io.github.ckdgus6068.jellycalendar.ui.common.SectionTitle
import io.github.ckdgus6068.jellycalendar.ui.common.SwitchRow
import io.github.ckdgus6068.jellycalendar.ui.common.squishyClick
import io.github.ckdgus6068.jellycalendar.ui.keepWords
import io.github.ckdgus6068.jellycalendar.ui.theme.LocalJellyColors
import java.time.Instant
import java.time.ZoneId

/**
 * "구글 캘린더" in settings: mirroring the jellies with a calendar on the phone. Off until the
 * person turns it on, since the jellies then leave the phone for their Google account.
 */
@Composable
fun CalendarSyncSection(
    state: CalendarSyncState,
    host: CalendarHost,
    onChange: ((CalendarSyncState) -> CalendarSyncState) -> Unit,
    nowMillis: () -> Long = { System.currentTimeMillis() },
) {
    val colors = LocalJellyColors.current
    val syncing by host.syncing.collectAsState()
    var picking by remember { mutableStateOf(false) }
    var askRemove by remember { mutableStateOf(false) }
    var askShared by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun turnOn() {
        onChange { it.copy(enabled = true) }
        host.changed()
        if (state.calendarId <= 0L) picking = true
    }

    SectionTitle("구글 캘린더")
    Text(
        keepWords("내 젤리를 구글 캘린더와 양방향으로 맞춰요. 폰·PC·다른 앱 어디서 바꿔도 같이 반영돼요."),
        color = colors.textSub,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    )
    SwitchRow(
        title = "구글 캘린더 연동",
        description = "켜면 젤리의 제목·날짜·시간·메모가 고른 구글 캘린더에 올라가요(구글 서버에 저장돼요).",
        checked = state.enabled,
        onChange = { on ->
            message = null
            if (on) {
                host.requestPermission { granted ->
                    if (granted) {
                        turnOn()
                    } else {
                        message = "캘린더 권한을 허용해야 연동할 수 있어요. 예전에 거절했다면 휴대폰 설정의 " +
                            "애플리케이션 > 젤리 캘린더 > 권한에서 캘린더를 허용해 주세요."
                    }
                }
            } else {
                onChange { it.copy(enabled = false) }
                host.changed()
                if (state.mirrorShared || state.links.any { it.origin == CalendarLink.ORIGIN_APP }) askRemove = true
            }
        },
    )

    if (state.enabled) {
        Row(
            Modifier
                .fillMaxWidth()
                .squishyClick { picking = true }
                .clip(RoundedCornerShape(14.dp))
                .background(colors.surfaceSoft)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("연동할 캘린더", color = colors.textSub, fontSize = 12.sp)
                Text(
                    if (state.calendarId > 0L) "${state.calendarName} · ${state.accountName}" else "선택해 주세요",
                    color = if (state.calendarId > 0L) colors.text else colors.accent,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text("›", color = colors.textSub, fontSize = 22.sp)
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            JellyButton(
                if (syncing) "맞추는 중…" else "지금 동기화",
                onClick = {
                    message = null
                    host.syncNow()
                },
                filled = false,
                color = colors.text,
                enabled = state.calendarId > 0L && !syncing,
                small = true,
            )
            val last = when {
                !host.hasPermission() -> "캘린더 권한이 꺼져 있어서 멈춰 있어요. 휴대폰 설정에서 다시 허용해 주세요."
                state.lastSyncSummary.isEmpty() -> "아직 맞춘 적이 없어요"
                state.lastSyncAt > 0L -> "${ago(state.lastSyncAt, nowMillis())} · ${state.lastSyncSummary}"
                else -> state.lastSyncSummary
            }
            Text(keepWords(last), color = colors.textSub, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.weight(1f))
        }
        SwitchRow(
            title = "반복 젤리도 캘린더에 넣기",
            description = "루틴·근무 패턴으로 생긴 젤리도 올라가요. 앱에서 한 번 펼쳐 본 날의 것부터 올라가요.",
            checked = state.includeRoutineJellies,
            onChange = { on ->
                onChange { it.copy(includeRoutineJellies = on) }
                host.changed()
            },
        )
        SwitchRow(
            title = "공유 젤리를 캘린더에 표시 (읽기 전용)",
            description = "공유 달력의 암호 키는 이 폰을 벗어나지 않아요. ‘공유 젤리’ 탭에 보이는 일정만 사본으로 넣고, " +
                "앱의 젤리로는 가져오지 않아요.",
            checked = state.mirrorShared,
            onChange = { on ->
                message = null
                if (on) {
                    askShared = true
                } else {
                    onChange { it.copy(mirrorShared = false) }
                    host.removeShared { removed ->
                        message = if (removed >= 0) "캘린더에서 공유 사본 ${removed}개를 지웠어요" else "캘린더에서 공유 사본을 지우지 못했어요"
                    }
                }
            },
        )
        SharedPushSection(state = state, host = host, onChange = onChange, nowMillis = nowMillis)
        Text(
            keepWords(
                "캘린더의 반복 일정과 종일 일정, 오늘 이전 일정은 젤리로 가져오지 않아요. " +
                    "구글에 올라가거나 내려오는 데는 몇 초에서 몇 분 걸릴 수 있어요.",
            ),
            color = colors.textSub,
            fontSize = 12.sp,
            lineHeight = 16.sp,
        )
    }
    message?.let {
        Text(keepWords(it), color = colors.danger, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 6.dp))
    }

    if (picking) {
        CalendarPickerDialog(
            host = host,
            currentId = state.calendarId,
            onPick = { choice ->
                picking = false
                onChange {
                    it.copy(
                        enabled = true,
                        calendarId = choice.id,
                        calendarName = choice.displayName,
                        accountName = choice.accountName,
                        accountType = choice.accountType,
                        calendarOwner = choice.owner,
                        // Links belong to one calendar; the markers find the jellies' events again.
                        links = if (choice.id == it.calendarId) it.links else emptyList(),
                        lastSyncSummary = if (choice.id == it.calendarId) it.lastSyncSummary else "",
                        lastSyncAt = if (choice.id == it.calendarId) it.lastSyncAt else 0L,
                    )
                }
                host.changed()
            },
            onDismiss = { picking = false },
        )
    }

    if (askRemove) {
        AlertDialog(
            onDismissRequest = { askRemove = false },
            title = { Text("캘린더에 보낸 젤리 일정") },
            text = {
                val sent = if (state.mirrorShared) "캘린더에 보낸 젤리 일정과 공유 사본은" else "캘린더에 보낸 젤리 일정은"
                Text(keepWords("$sent 그대로 남아 있어요. 지울까요? 캘린더에서 가져온 일정은 지우지 않아요."))
            },
            confirmButton = {
                TextButton(onClick = {
                    askRemove = false
                    host.removeSent { removed ->
                        message = if (removed >= 0) "캘린더에서 젤리 일정 ${removed}개를 지웠어요" else "캘린더에서 지우지 못했어요"
                    }
                }) { Text("지우기", color = colors.danger) }
            },
            dismissButton = {
                TextButton(onClick = { askRemove = false }) { Text("그대로 두기") }
            },
        )
    }

    if (askShared) {
        AlertDialog(
            onDismissRequest = { askShared = false },
            title = { Text("공유 일정을 캘린더에 넣을까요?") },
            text = {
                Text(
                    keepWords(
                        "공유 달력은 들어온 사람의 기기에서만 열리도록 암호화돼 있지만, 캘린더에 넣은 사본은 그렇지 않아요. " +
                            "사본의 제목·날짜·시간은 구글 서버에 그대로 저장돼요. 함께 쓰는 사람에게 먼저 동의를 받아 주세요.\n\n" +
                            "‘공유 젤리’ 탭을 열면 그때 보이는 공유 일정이 들어가요. 메모는 넣지 않고, 공유 일정이 바뀌거나 지워지면 사본도 따라가요.",
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    askShared = false
                    onChange { it.copy(mirrorShared = true) }
                    host.changed()
                }) { Text("넣기") }
            },
            dismissButton = {
                TextButton(onClick = { askShared = false }) { Text("취소") }
            },
        )
    }
}

/** "연동할 캘린더 선택": the phone's calendars by account, the ones the app cannot write to dimmed. */
@Composable
private fun CalendarPickerDialog(
    host: CalendarHost,
    currentId: Long,
    onPick: (CalendarChoice) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalJellyColors.current
    var choices by remember { mutableStateOf<List<CalendarChoice>?>(null) }
    LaunchedEffect(Unit) { choices = host.calendars() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("연동할 캘린더 선택") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                val list = choices
                when {
                    list == null -> Text("캘린더를 찾는 중…", color = colors.textSub, fontSize = 14.sp)
                    list.none { it.isGoogle } -> Text(
                        keepWords(
                            "구글 계정 캘린더가 안 보여요. 휴대폰 설정의 계정 관리에서 구글 계정의 ‘캘린더’ 동기화가 켜져 있는지 확인해 주세요.",
                        ),
                        color = colors.text,
                        fontSize = 14.sp,
                    )
                }
                var account: String? = null
                for (choice in list.orEmpty()) {
                    if (choice.accountName != account) {
                        account = choice.accountName
                        Text(
                            choice.accountName.ifEmpty { "이 휴대폰" },
                            color = colors.textSub,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                        )
                    }
                    CalendarChoiceRow(choice, selected = choice.id == currentId, onClick = { onPick(choice) })
                }
                Text(
                    keepWords(
                        "젤리 전용 캘린더를 권장해요. 구글 캘린더 앱이나 웹에서 ‘젤리’ 캘린더를 먼저 만들고, " +
                            "휴대폰에 내려온 뒤 여기서 골라 주세요.",
                    ),
                    color = colors.textSub,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(top = 14.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("닫기") }
        },
    )
}

@Composable
private fun CalendarChoiceRow(choice: CalendarChoice, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalJellyColors.current
    val badges = buildList {
        if (choice.isPrimary) add("기본")
        if (choice.sharedWithMe) add("공유받음")
        if (!choice.writable) add("읽기 전용")
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) colors.accent.copy(alpha = 0.14f) else colors.surfaceSoft)
            .squishyClick(enabled = choice.writable, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            choice.displayName + if (badges.isEmpty()) "" else "  · ${badges.joinToString(" · ")}",
            color = if (choice.writable) colors.text else colors.textSub,
            fontSize = 15.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        )
        if (choice.isPrimary && choice.writable) {
            Text(
                keepWords("기본 캘린더를 고르면 거기 있는 일정이 모두 젤리로 들어와요."),
                color = colors.textSub,
                fontSize = 11.sp,
                lineHeight = 14.sp,
            )
        }
    }
}

/** "방금", "5분 전", "3시간 전", "어제", "12월 9일". */
internal fun ago(millis: Long, now: Long): String {
    val minutes = (now - millis) / 60_000L
    if (minutes < 1) return "방금"
    if (minutes < 60) return "${minutes}분 전"
    val zone = ZoneId.systemDefault()
    val day = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when {
        day == today -> "${minutes / 60}시간 전"
        day == today.minusDays(1) -> "어제"
        else -> "${day.monthValue}월 ${day.dayOfMonth}일"
    }
}
