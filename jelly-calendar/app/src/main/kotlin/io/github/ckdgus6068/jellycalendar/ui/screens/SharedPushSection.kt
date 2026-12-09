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
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ckdgus6068.jellycalendar.core.CalendarSyncState
import io.github.ckdgus6068.jellycalendar.core.SharedSpace
import io.github.ckdgus6068.jellycalendar.ui.CalendarHost
import io.github.ckdgus6068.jellycalendar.ui.common.JellyButton
import io.github.ckdgus6068.jellycalendar.ui.common.JellyChip
import io.github.ckdgus6068.jellycalendar.ui.common.SwitchRow
import io.github.ckdgus6068.jellycalendar.ui.common.squishyClick
import io.github.ckdgus6068.jellycalendar.ui.keepWords
import io.github.ckdgus6068.jellycalendar.ui.theme.LocalJellyColors

/**
 * "공유 젤리로 자동 올리기", under the Google Calendar settings: the jellies (and, in tag mode, the
 * tagged all-day events) put up in a shared calendar through the shared page, which holds the keys.
 * Off until the person turns it on and agrees, since the people in that calendar then see them.
 */
@Composable
internal fun SharedPushSection(
    state: CalendarSyncState,
    host: CalendarHost,
    onChange: ((CalendarSyncState) -> CalendarSyncState) -> Unit,
    nowMillis: () -> Long,
) {
    val colors = LocalJellyColors.current
    val spaces by host.sharedSpaces.collectAsState()
    var askOn by remember { mutableStateOf(false) }
    var askOff by remember { mutableStateOf(false) }
    var editingTag by remember { mutableStateOf(false) }
    var pickingSpace by remember { mutableStateOf(false) }

    SwitchRow(
        title = "공유 젤리로 자동 올리기",
        description = if (state.shareTagOnly) {
            "제목에 ‘${state.shareTag}’를 붙인 젤리를 공유 젤리에도 올려요. 함께 쓰는 사람에게 보여요."
        } else {
            "시간을 정한 젤리를 공유 젤리에도 올려요(반복 젤리는 빼고). 함께 쓰는 사람에게 보여요."
        },
        checked = state.shareToShared,
        onChange = { on ->
            if (on) {
                askOn = true
            } else if (state.shareLinks.isNotEmpty()) {
                askOff = true
            } else {
                onChange { it.copy(shareToShared = false, sharePurge = false) }
            }
        },
    )

    if (state.shareToShared) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(colors.surfaceSoft)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("무엇을 올릴까요", color = colors.textSub, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                JellyChip("‘${state.shareTag}’ 붙인 것만", selected = state.shareTagOnly, onClick = {
                    if (!state.shareTagOnly) {
                        onChange { it.copy(shareTagOnly = true) }
                        host.changed()
                    }
                })
                JellyChip("전부", selected = !state.shareTagOnly, onClick = {
                    if (state.shareTagOnly) {
                        onChange { it.copy(shareTagOnly = false) }
                        host.changed()
                    }
                })
            }
            Text(
                keepWords(
                    if (state.shareTagOnly) {
                        "제목 어디에든 ‘${state.shareTag}’가 있으면 올라가요(올릴 때는 빼고). 캘린더에서 ‘${state.shareTag}’를 붙인 종일 일정(연가 등)도 날마다 하나씩 올라가요."
                    } else {
                        "날짜와 시간이 있는 젤리가 모두 올라가요. 루틴·근무 패턴으로 생긴 젤리와 종일 일정은 ‘${state.shareTag}’를 붙인 것만 올라가요."
                    },
                ),
                color = colors.textSub,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
            SettingRow(label = "표시 단어", value = state.shareTag, onClick = { editingTag = true })
            SettingRow(
                label = "올릴 공유 달력",
                value = spaces?.firstOrNull { it.id == state.shareSpaceId }?.name?.takeIf { it.isNotBlank() }
                    ?: if (state.shareSpaceId.isEmpty()) "공유 젤리에서 열어 둔 달력" else "고른 달력",
                onClick = { pickingSpace = true },
            )
        }
        SwitchRow(
            title = "메모도 함께 보내기",
            description = "끄면 제목·날짜·시간만 올라가요.",
            checked = state.shareNotes,
            onChange = { on ->
                onChange { it.copy(shareNotes = on) }
                host.changed()
            },
        )
    }

    if (state.shareToShared || state.sharePurge) {
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            JellyButton(
                if (state.shareToShared) "지금 올리기" else "지금 지우기",
                onClick = { host.pushShared() },
                filled = false,
                color = colors.text,
                enabled = state.calendarId > 0L,
                small = true,
            )
            val last = when {
                state.shareLastSummary.isEmpty() -> "아직 올린 적이 없어요"
                state.shareLastAt > 0L -> "${ago(state.shareLastAt, nowMillis())} · ${state.shareLastSummary}"
                else -> state.shareLastSummary
            }
            Text(keepWords(last), color = colors.textSub, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.weight(1f))
        }
    }

    if (askOn) {
        AlertDialog(
            onDismissRequest = { askOn = false },
            title = { Text("공유 젤리에 올릴까요?") },
            text = {
                Text(
                    keepWords(
                        (if (state.shareTagOnly) "제목에 ‘${state.shareTag}’를 붙인 젤리가" else "시간을 정한 젤리가") +
                            " 공유 달력에도 올라가서 함께 쓰는 사람 화면에 보여요. 함께 쓰는 사람에게 먼저 알려 주세요.\n\n" +
                            "공유 달력과 똑같이 암호화돼 올라가요. 이 폰에서 바꾸거나 지우면 공유 달력도 따라가고, " +
                            "공유 달력에서 누가 지운 일정은 다시 올리지 않아요. 공유 달력에서 직접 만든 일정은 건드리지 않아요.",
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    askOn = false
                    onChange { it.copy(shareToShared = true, sharePurge = false) }
                    host.pushShared()
                }) { Text("올리기") }
            },
            dismissButton = {
                TextButton(onClick = { askOn = false }) { Text("취소") }
            },
        )
    }

    if (askOff) {
        AlertDialog(
            onDismissRequest = { askOff = false },
            title = { Text("공유 젤리에 올린 일정") },
            text = {
                Text(
                    keepWords(
                        "공유 젤리에 올린 일정 ${state.shareLinks.size}개를 지울까요? 함께 쓰는 사람 화면에서도 사라져요. " +
                            "그대로 두면 공유 달력에 남고, 이후로는 따라 바뀌지 않아요.",
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    askOff = false
                    onChange { it.copy(shareToShared = false, sharePurge = true) }
                    host.pushShared()
                }) { Text("지우기", color = colors.danger) }
            },
            dismissButton = {
                TextButton(onClick = {
                    askOff = false
                    onChange { it.copy(shareToShared = false, sharePurge = false, shareLinks = emptyList()) }
                }) { Text("그대로 두기") }
            },
        )
    }

    if (editingTag) {
        TagDialog(
            current = state.shareTag,
            onSave = { tag ->
                editingTag = false
                if (tag != state.shareTag) {
                    onChange { it.copy(shareTag = tag) }
                    host.changed()
                }
            },
            onDismiss = { editingTag = false },
        )
    }

    if (pickingSpace) {
        SpacePickerDialog(
            spaces = spaces,
            currentId = state.shareSpaceId,
            onOpen = { host.refreshSharedSpaces() },
            onPick = { space ->
                pickingSpace = false
                if (space.id != state.shareSpaceId) {
                    onChange { it.copy(shareSpaceId = space.id) }
                    host.changed()
                }
            },
            onDismiss = { pickingSpace = false },
        )
    }
}

@Composable
private fun SettingRow(label: String, value: String, onClick: () -> Unit) {
    val colors = LocalJellyColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .squishyClick(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = colors.textSub, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(value, color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text("  ›", color = colors.textSub, fontSize = 18.sp)
    }
}

@Composable
private fun TagDialog(current: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    val colors = LocalJellyColors.current
    var text by remember { mutableStateOf(current) }
    val tag = text.trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("표시 단어") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    keepWords("젤리 제목에 이 단어가 있으면 공유 젤리에 올라가요. 올릴 때는 제목에서 빼요."),
                    color = colors.textSub,
                    fontSize = 13.sp,
                )
                BasicTextField(
                    value = text,
                    onValueChange = { text = it.take(MAX_TAG).replace("\n", "") },
                    singleLine = true,
                    cursorBrush = SolidColor(colors.accent),
                    textStyle = TextStyle(color = colors.text, fontSize = 17.sp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surfaceSoft)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(tag) }, enabled = tag.isNotEmpty()) { Text("저장") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("취소") }
        },
    )
}

/** "올릴 공유 달력": the shared calendars the shared page lists for this phone. */
@Composable
private fun SpacePickerDialog(
    spaces: List<SharedSpace>?,
    currentId: String,
    onOpen: () -> Unit,
    onPick: (SharedSpace) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalJellyColors.current
    LaunchedEffect(Unit) { onOpen() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("올릴 공유 달력") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                when {
                    spaces == null -> Text(
                        keepWords("공유 젤리 화면에서 달력 목록을 받는 중이에요. 로그인이 안 돼 있다면 ‘공유 젤리’ 탭에서 먼저 로그인해 주세요."),
                        color = colors.textSub,
                        fontSize = 14.sp,
                    )
                    spaces.isEmpty() -> Text(
                        keepWords("아직 들어간 공유 달력이 없어요. ‘공유 젤리’ 탭에서 달력을 만들거나 초대를 받아 주세요."),
                        color = colors.text,
                        fontSize = 14.sp,
                    )
                }
                for (space in spaces.orEmpty()) {
                    val selected = space.id == currentId
                    Text(
                        space.name.ifBlank { "이름 없는 달력" },
                        color = colors.text,
                        fontSize = 15.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) colors.accent.copy(alpha = 0.14f) else colors.surfaceSoft)
                            .squishyClick { onPick(space) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
                Text(
                    keepWords("다른 달력을 고르면 이미 올린 일정도 그 달력으로 옮겨져요."),
                    color = colors.textSub,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("닫기") }
        },
    )
}

private const val MAX_TAG = 12
