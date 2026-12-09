#!/usr/bin/env bash
# Installs the APK on a running emulator, opens the app, walks through the main screens and
# records screenshots and the log. Fails when the app crashes or is not running at the end.
set -uo pipefail

apk="$1"
out="$2"
pkg="io.github.ckdgus6068.jellycalendar"
mkdir -p "$out"

shot() {
    adb exec-out screencap -p > "$out/$1.png"
}

# Taps the first on-screen element whose text is exactly "$1".
tap_text() {
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    adb exec-out cat /sdcard/ui.xml > "$out/ui.xml"
    local bounds
    bounds=$(grep -o "text=\"$1\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" "$out/ui.xml" | head -n 1 |
        sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/')
    if [ -z "$bounds" ]; then
        echo "::warning::no element with text $1"
        return 1
    fi
    set -- $bounds
    adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
}

# Like tap_text, but the lowest match on screen: the view buttons sit in the bottom bar, while the
# same words ("일" for Sunday) can also appear higher up in the calendar.
tap_bottom() {
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    adb exec-out cat /sdcard/ui.xml > "$out/ui.xml"
    local bounds
    bounds=$(grep -o "text=\"$1\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" "$out/ui.xml" |
        sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' | sort -k2,2n | tail -n 1)
    if [ -z "$bounds" ]; then
        echo "::warning::no element with text $1"
        return 1
    fi
    set -- $bounds
    adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
}

# The screen's elements, with the word joiners the app puts between Korean letters (so that lines
# wrap between words) taken out, so that a label can be looked for as it reads.
dump_plain() {
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    adb exec-out cat /sdcard/ui.xml | sed 's/\xe2\x81\xa0//g' > "$out/ui.xml"
}

# Taps the first element whose text (or, with "content-desc" as "$2", description) is exactly "$1".
tap_label() {
    dump_plain
    local bounds
    bounds=$(grep -o "${2:-text}=\"$1\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" "$out/ui.xml" | head -n 1 |
        sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/')
    if [ -z "$bounds" ]; then
        echo "::warning::no element labelled $1"
        return 1
    fi
    set -- $bounds
    adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
}

# Scrolls down until an element with text "$1" is on screen.
scroll_to() {
    local size w h
    size=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -n 1)
    w=${size%x*}
    h=${size#*x}
    for _ in 1 2 3 4 5 6 7 8 9 10; do
        dump_plain
        grep -q "text=\"$1\"" "$out/ui.xml" && return 0
        adb shell input swipe $(( w / 2 )) $(( h * 3 / 4 )) $(( w / 2 )) $(( h / 3 )) 400
        sleep 1
    done
    echo "::warning::$1 never came on screen"
    return 1
}

alive() {
    [ -n "$(adb shell pidof "$pkg" | tr -d '\r')" ]
}

adb install -r "$apk" || { echo "::error::install failed"; exit 1; }
adb shell dumpsys package "$pkg" | grep -E "versionCode|versionName" | head -n 2
adb logcat -c
adb shell am start -W -n "$pkg/.MainActivity"
sleep 12
shot 1-first-launch
alive || echo "::error::app died right after launch"

# The how-to screen opens on the first launch; back returns to the calendar's box view.
adb shell input keyevent KEYCODE_BACK
sleep 5
shot 2-box

tap_bottom "주" && sleep 4 && shot 3-week
tap_bottom "일" && sleep 4 && shot 4-day
tap_bottom "달" && sleep 4 && shot 4b-month
tap_bottom "상자" && sleep 6 && shot 5-box-again
tap_text "공유 젤리" && sleep 12 && shot 5b-shared
tap_text "모두" && sleep 8 && shot 5c-all
tap_text "내 젤리" && sleep 3

# The shared page reports the size it sees. A web view laid out without a height (CSS vh of 0)
# squashes the page's bottom sheets into a sliver.
viewport=$(adb logcat -d | grep -o 'jelly-share viewport [^"]*' | tail -n 1)
echo "shared page: ${viewport:-did not report its viewport}"
flat_page=0
if echo "$viewport" | grep -Eq 'vh100=0$'; then
    echo "::error::the shared page sees a zero viewport height"
    flat_page=1
fi

# Settings, with the Google Calendar sync turned on (the permission granted ahead, so no system
# dialog): the auto-share switch under it is shown, not tapped.
adb shell pm grant "$pkg" android.permission.READ_CALENDAR
adb shell pm grant "$pkg" android.permission.WRITE_CALENDAR
if tap_label "메뉴" content-desc && sleep 2 && tap_label "설정" && sleep 3 && scroll_to "구글 캘린더 연동"; then
    tap_label "구글 캘린더 연동" && sleep 3
    # The calendar picker opens; the emulator has no Google calendar to pick.
    shot 7a-calendar-picker
    adb shell input keyevent KEYCODE_BACK
    sleep 2
    scroll_to "공유 젤리로 자동 올리기" && sleep 1
    shot 7b-settings-auto-share
    grep -q 'text="공유 젤리로 자동 올리기"' "$out/ui.xml" || echo "::warning::the auto-share switch is not in settings"
    adb shell input keyevent KEYCODE_BACK
    sleep 2
fi

# Cold start again, now with saved data and the guide already seen.
adb shell am force-stop "$pkg"
adb shell am start -W -n "$pkg/.MainActivity"
sleep 10
shot 6-second-launch

adb logcat -d > "$out/logcat.txt"
adb logcat -d -b crash > "$out/crash.txt" 2>/dev/null || true

status=$flat_page
grep -E 'CONSOLE.*(Uncaught|TypeError|ReferenceError)' "$out/logcat.txt" | head -n 20
# Only the app's own crashes count: uiautomator, which this script runs to find the tabs, now and
# then dies by itself ("FATAL EXCEPTION: UiAutomation") without anything being wrong with the app.
# Java crashes name the app's process; native ones (tombstones) show ">>> package <<<".
app_crash="AndroidRuntime: Process: $pkg|>>> $pkg <<<"
if grep -qE "$app_crash" "$out/logcat.txt" "$out/crash.txt" 2>/dev/null; then
    echo "::error::the app crashed"
    grep -h -E -B 2 -A 40 "$app_crash" "$out/logcat.txt" | head -n 160
    status=1
elif grep -q "FATAL EXCEPTION" "$out/logcat.txt"; then
    echo "::warning::another process crashed (not the app):"
    grep -A 3 "FATAL EXCEPTION" "$out/logcat.txt" | head -n 8
fi
if ! alive; then
    echo "::error::the app is not running at the end"
    status=1
fi
grep -E "AndroidRuntime|$pkg" "$out/logcat.txt" | tail -n 60
exit $status
