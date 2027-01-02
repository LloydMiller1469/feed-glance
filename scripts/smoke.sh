#!/usr/bin/env bash
# Opens the app on the emulator with sample stories, visits every screen, fails on any crash,
# and prints screenshots as base64 so they can be read from the log.
APK=app/build/outputs/apk/release/app-release.apk
PKG=com.feedglance.app
adb install -r "$APK"
# Other apps on the emulator image (Gmail, say) sometimes crash on their own: don't let their dialogs cover the screen
adb shell settings put global hide_error_dialogs 1 || true
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1 || true
adb logcat -c
FAIL=0

crashed() {
  # Only our own app's crashes count
  if adb logcat -d | grep -A 2 "FATAL EXCEPTION" | grep -q "Process: $PKG"; then
    echo "::error::The app crashed ($1)"
    adb logcat -d | grep -A 40 "FATAL EXCEPTION"
    adb logcat -c
    return 0
  fi
  if [ -z "$(adb shell pidof $PKG)" ]; then
    echo "::error::The app stopped running ($1)"
    adb logcat -d | grep -iE "feedglance|chromium|render process|ANR in|has died|lowmemorykiller" | tail -60
    adb logcat -c
    return 0
  fi
  return 1
}

shot() {
  adb exec-out screencap -p > "shot_$1.png"
  echo "SCREENSHOT_${1}_START"
  base64 -w 20000 "shot_$1.png"
  echo
  echo "SCREENSHOT_${1}_END"
}

# The middle of the first view whose text or description matches (or id/...), or nothing
find_xy() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml ui.xml >/dev/null 2>&1
  python3 - "$1" <<'PY'
import re, sys
want = sys.argv[1]
xml = open("ui.xml", encoding="utf-8").read()
for m in re.finditer(r'<node [^>]*>', xml):
    n = m.group(0)
    hit = f'text="{want}"' in n or f'content-desc="{want}"' in n or (want.startswith("id/") and f':{want}"' in n) \
        or (want.startswith("~") and (want[1:] in n))
    if hit:
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        if b:
            x1, y1, x2, y2 = map(int, b.groups())
            print((x1 + x2) // 2, (y1 + y2) // 2)
            break
PY
}

tapText() {
  XY=$(find_xy "$1")
  # Something low on the screen may sit under the floating tab bar: nudge the list up a little first
  # (only for long labels such as story titles; buttons on the bars stay where they are)
  if [ -n "$XY" ] && [ ${#1} -gt 24 ] && [ "${XY#* }" -gt $((H * 83 / 100)) ]; then
    adb shell input swipe $((W / 2)) $((H * 6 / 10)) $((W / 2)) $((H * 4 / 10)) 400; sleep 1
    XY=$(find_xy "$1")
  fi
  if [ -z "$XY" ] && [ ${#1} -le 24 ]; then
    # The tab bar steps aside while scrolling down: a small scroll up brings it back
    adb shell input swipe $((W / 2)) $((H * 4 / 10)) $((W / 2)) $((H * 6 / 10)) 400; sleep 1
    XY=$(find_xy "$1")
  fi
  if [ -n "$XY" ]; then adb shell input tap $XY; return 0; fi
  echo "(couldn't find \"$1\" on screen)"; return 1
}

# Like tapText, scrolling down the list up to four times to find it
tapScroll() {
  for i in $(seq 1 ${2:-5}); do
    XY=$(find_xy "$1")
    if [ -n "$XY" ]; then adb shell input tap $XY; return 0; fi
    adb shell input swipe $((W / 2)) $((H * 7 / 10)) $((W / 2)) $((H * 4 / 10)) 300; sleep 1
  done
  echo "(couldn't find \"$1\" even after scrolling)"; return 1
}

read W H < <(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1 | tr 'x' ' ')
X=$((W / 2)); Y1=$((H * 7 / 10)); Y2=$((H * 3 / 10))
up() { adb shell input swipe $X $Y1 $X $Y2 400; sleep 1; }
down() { adb shell input swipe $X $Y2 $X $Y1 400; sleep 1; }

start() {
  adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1 || true
  adb shell am force-stop $PKG
  adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true "$@"
  sleep 5
}

# 1. Today
start
crashed "launch" && FAIL=1
shot Today
up; shot TodayLower; down

# 2. The other tabs
for TAB in Discover Feeds Saved; do
  if tapText "$TAB"; then
    sleep 3
    crashed "$TAB tab" && FAIL=1
    shot "$TAB"
  else
    echo "::error::Couldn't find the $TAB tab"; FAIL=1
  fi
done
tapText "Discover"; sleep 2; up; shot DiscoverLower
tapText "Today"; sleep 2

# 3. Reading: the top story, scrolled, and the Aa panel
if tapText "Small websites are having a moment again"; then
  sleep 4
  crashed "article" && FAIL=1
  shot Article
  up; up; shot ArticleVideo
  up; up; shot ArticleLower
  # A picture in the article opens full screen
  if tapText "A link page with stacked buttons" || tapText "A personal homepage"; then
    sleep 3; crashed "picture viewer" && FAIL=1; shot Viewer
    adb shell input swipe $((W * 5 / 6)) $((H / 2)) $((W / 6)) $((H / 2)) 250; sleep 2; shot ViewerNext
    adb shell input keyevent KEYCODE_BACK; sleep 2
  fi
  tapText "Text, pictures and video" && sleep 2 && { crashed "reading panel" && FAIL=1; shot ReadingPanel; adb shell input keyevent KEYCODE_BACK; sleep 1; }
  tapText "Next" && sleep 3 && { crashed "next story" && FAIL=1; shot ArticleNext; }
  adb shell input keyevent KEYCODE_BACK; sleep 2
  shot TodayAfterReading
else
  echo "::error::Couldn't open the top story"; FAIL=1
fi

# 4. One feed, and its menu
start --es open feeds
tapScroll "Open Web Weekly" && sleep 3 && { crashed "feed" && FAIL=1; shot Feed; }
tapText "More for this feed" && sleep 2 && { crashed "feed menu" && FAIL=1; shot FeedMenu; adb shell input keyevent KEYCODE_BACK; sleep 1; }
adb shell input keyevent KEYCODE_BACK; sleep 1

# 5. Swiping stories, then Mark all read and its Undo
start
up
XY=$(find_xy "~A year of growing tomatoes")
if [ -n "$XY" ]; then
  set -- $XY
  adb shell input swipe $((W / 6)) $2 $((W * 5 / 6)) $2 300; sleep 2
  crashed "swipe right" && FAIL=1
  shot SwipedRead
fi
XY=$(find_xy "~Building a tiny weather display")
if [ -n "$XY" ]; then
  set -- $XY
  adb shell input swipe $((W * 5 / 6)) $2 $((W / 6)) $2 300; sleep 1
  crashed "swipe left" && FAIL=1
  shot SwipedSave
fi
down; up
tapText "Mark all read" && sleep 1 && { crashed "mark all read" && FAIL=1; shot MarkedAllRead; }
tapText "Undo" && sleep 2 && { crashed "undo" && FAIL=1; shot Undone; }

# 6. Settings
start --es open settings
sleep 2
crashed "settings" && FAIL=1
shot Settings
up; shot Settings2
up; shot Settings3
up; shot Settings4

# 6b. New in this version: list styles, page colours, search, mute words, picture swipe-down
start --es style compact
crashed "compact list" && FAIL=1
shot Compact
start --es style magazine
crashed "magazine" && FAIL=1
shot Magazine
up; shot MagazineLower
start --es page paper
if tapText "Small websites are having a moment again"; then
  sleep 4; crashed "paper page" && FAIL=1; shot ReaderPaper
  tapText "Text, pictures and video" && sleep 2 && { up; shot ReadingPanelPaper; adb shell input keyevent KEYCODE_BACK; sleep 1; }
  # A picture zooms out of the page; dragging it down puts it back
  up; up; up; up
  if tapText "A link page with stacked buttons" || tapText "A personal homepage"; then
    sleep 1; shot ViewerOpening; sleep 2
    adb shell input swipe $X $((H / 2)) $X $((H * 9 / 10)) 350; sleep 2
    crashed "viewer swipe down" && FAIL=1
    shot ViewerDismissed
  fi
fi
start --es page black
tapText "Small websites are having a moment again" && sleep 4 && { crashed "black page" && FAIL=1; shot ReaderBlack; }
start --es open search --es q tomato
sleep 3
crashed "search" && FAIL=1
shot Search
start --es open mute
sleep 2
if tapText "Add a word or phrase"; then
  adb shell input text "crypto"; sleep 1
  tapText "Add"; sleep 2
fi
crashed "mute words" && FAIL=1
shot Mute
start --es mute crypto --ez muteDim true --es style compact
up; up; sleep 1
crashed "muted dimmed" && FAIL=1
shot MutedDimmed
start
XY=$(find_xy "~Sky and Signal,")
if [ -n "$XY" ]; then
  adb shell input swipe $XY $XY 900; sleep 2
  crashed "favourite menu" && FAIL=1
  shot FavouriteMenu
  adb shell input keyevent KEYCODE_BACK; sleep 1
fi

# 6c. Notifications, widgets, offline reading and Listen
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true
start --es open notifications
sleep 2
crashed "notification settings" && FAIL=1
tapText "Daily digest" && sleep 2
shot NotifySettings
up; shot NotifySettings2
start --es open digest
sleep 3
adb shell cmd statusbar expand-notifications; sleep 3
crashed "digest" && FAIL=1
shot Notifications
adb shell cmd statusbar collapse; sleep 1
start --es open widgets
sleep 4
crashed "widgets" && FAIL=1
shot Widgets
start --es open offline
sleep 2
crashed "offline page" && FAIL=1
shot Offline
start
if tapText "Small websites are having a moment again"; then
  sleep 4
  if tapText "Listen"; then
    sleep 6
    crashed "listen" && FAIL=1
    shot Listen
  fi
fi

# 6d. Podcasts: the episode list, playing, the mini player, the reader's player and the media notification
start --es open feeds
if tapScroll "The Small Web Show"; then
  sleep 3
  crashed "podcast" && FAIL=1
  shot Podcast
  if tapText "Play #42 Why personal websites are back"; then
    sleep 5
    crashed "playing" && FAIL=1
    shot PodcastPlaying
    tapText "#42 Why personal websites are back" && sleep 4 && { crashed "episode reader" && FAIL=1; shot EpisodeReader; }
    adb shell cmd statusbar expand-notifications; sleep 3
    shot MediaNotification
    adb shell cmd statusbar collapse; sleep 1
    tapText "Pause"; sleep 1
  fi
fi

# 6e. A tablet-sized screen: list and story side by side
adb shell wm size 2560x1600; adb shell wm density 320; sleep 3
start
crashed "tablet" && FAIL=1
shot Tablet
tapText "Small websites are having a moment again" && sleep 4 && { crashed "tablet reader" && FAIL=1; shot TabletReading; }
tapText "Next" && sleep 3 && shot TabletNext
adb shell wm size reset; adb shell wm density reset; sleep 3

# 6f. Sort order, swiping between stories, picking up where you left off, duplicates, broken feeds,
#     keyword alerts, backup and restore
start --ez oldest true
crashed "oldest first" && FAIL=1
shot OldestFirst
if tapText "~List style"; then sleep 1; shot SortMenu; adb shell input keyevent KEYCODE_BACK; sleep 1; fi
start
if tapText "Small websites are having a moment again"; then
  sleep 4; shot ArticleAlsoIn
  up; up; up; sleep 1
  adb shell input keyevent KEYCODE_BACK; sleep 2
  tapText "Small websites are having a moment again" && sleep 2 && { crashed "picked up" && FAIL=1; shot PickedUp; }
  adb shell input swipe $((W * 85 / 100)) $((H / 2)) $((W * 10 / 100)) $((H / 2)) 120; sleep 4
  crashed "swipe to next" && FAIL=1
  shot SwipedNext
  adb shell input swipe $((W * 10 / 100)) $((H / 2)) $((W * 85 / 100)) $((H / 2)) 120; sleep 4
  shot SwipedBack
fi
start --es open feeds
sleep 2
shot BrokenFeeds
if tapText "Fix"; then
  for i in $(seq 1 20); do sleep 2; [ -n "$(find_xy 'Keep trying')$(find_xy 'Done')" ] && break; done
  crashed "fixing a feed" && FAIL=1
  shot FixResult
  adb shell input keyevent KEYCODE_BACK; sleep 1
fi
start --es alertWord balcony --es open notifications
sleep 2; up; up; sleep 1
shot AlertWords
start --es alertWord balcony --es open digest
sleep 3
adb shell cmd statusbar expand-notifications; sleep 3
shot KeywordAlert
adb shell cmd statusbar collapse; sleep 1
start --es open settings
if tapScroll "Back up" 12; then
  sleep 4; shot BackupPicker
  tapText "SAVE" || tapText "Save"; sleep 4
  crashed "backup" && FAIL=1
  if tapScroll "Restore a backup" 12; then
    sleep 4
    tapScroll "~Feed Glance backup" && sleep 4
    crashed "restore" && FAIL=1
    shot Restored
  fi
fi

# 6g. Mark read as you scroll: reaching the bottom counts for the last few stories
start --ez readOnScroll true
for i in 1 2 3 4 5 6 7 8; do adb shell input swipe $((W / 2)) $((H * 8 / 10)) $((W / 2)) $((H * 2 / 10)) 200; sleep 1; [ -n "$(find_xy '~marked read')" ] && break; done
sleep 1
crashed "bottom of the list" && FAIL=1
shot ListBottom
down; down; down; down; down; down; down; down; sleep 1
shot ListTopAfterScroll

# 6h. Round three: history, folders, reading time, saving a shared link, insights, the reader's menu,
#     the tab bar stepping aside and the unread badge
start --es open history
sleep 2; crashed "history" && FAIL=1
shot History
start --es folder Outdoors
crashed "folder" && FAIL=1
shot FolderOutdoors
start --es length short
crashed "short reads" && FAIL=1
shot ShortReads
start
up; up; sleep 2
shot NavHidden
XY=$(find_xy "~Saved")
[ -n "$XY" ] && { down; down; down; sleep 1; tapText "~Saved" && sleep 2 && shot SavedBadge; }
start
if tapText "Small websites are having a moment again"; then
  sleep 4
  tapText "~More: open in browser" && sleep 2 && { crashed "reader menu" && FAIL=1; shot ReaderMenu; adb shell input keyevent KEYCODE_BACK; sleep 1; }
fi
start --es open opening
sleep 2; crashed "opening settings" && FAIL=1
shot OpeningSettings
start --es open feeds
if tapScroll "Daily Maker"; then
  sleep 3; crashed "feed insight" && FAIL=1
  shot InsightCard
  tapText "~You skip most" && sleep 3 && { crashed "insights" && FAIL=1; shot Insights; }
fi
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.ShareActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "https://www.theverge.com/"
sleep 8
crashed "share sheet" && FAIL=1
shot ShareSheet
tapText "Save to read later" && sleep 6
adb shell am start -W -n $PKG/.MainActivity --es open saved
sleep 3
shot SavedLink

# 6i. Pull up at the end of a story to close it (or go to the next one)
for MODE in close next; do
  start --es pullAtEnd $MODE
  if tapText "Small websites are having a moment again"; then
    sleep 4
    # Quick flicks down through the story (and past its end) must not close it
    for i in 1 2 3 4 5 6; do adb shell input swipe $((W / 2)) $((H * 7 / 10)) $((W / 2)) $((H * 2 / 10)) 120; sleep 1; done
    sleep 1
    shot "FlickedToEnd_$MODE"
    # Hold the pull part-way up to see the card, then let go
    X=$((W / 2)); Y0=$((H * 6 / 10))
    adb shell input motionevent DOWN $X $Y0
    for d in 20 45 70 100 130 160 190; do adb shell input motionevent MOVE $X $((Y0 - d)); done
    sleep 1; shot "PullToClose_$MODE"
    adb shell input motionevent UP $X $((Y0 - 190))
    sleep 3
    crashed "pull at the end ($MODE)" && FAIL=1
    shot "AfterPull_$MODE"
  fi
done

# 7. Dark mode
adb shell cmd uimode night yes; sleep 2
start
crashed "dark" && FAIL=1
shot DarkToday
tapText "Small websites are having a moment again" && sleep 4 && { shot DarkArticle; adb shell input keyevent KEYCODE_BACK; sleep 1; }
tapText "Feeds" && sleep 2 && shot DarkFeeds
adb shell cmd uimode night no

# 8. Large text
adb shell settings put system font_scale 1.3; sleep 2
start
crashed "large text" && FAIL=1
shot LargeToday
adb shell settings put system font_scale 1.0

# 9. The real thing (informational): find and follow a live feed over the network
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --es open discover
sleep 4
if tapText "id/discoverInput"; then
  adb shell input text "https://hnrss.org/frontpage"
  adb shell input keyevent KEYCODE_ENTER
  for i in $(seq 1 15); do sleep 2; [ -n "$(find_xy '~Follow Hacker News')" ] && break; done
  crashed "live search" && FAIL=1
  shot LiveFound
  # Also: the suggestion card follows a real feed straight from its address
  tapText "Clear"; sleep 1
  if tapText "Follow"; then
    for i in $(seq 1 15); do sleep 2; [ -z "$(find_xy 'You might like')" ] && break; done
    crashed "live suggestion" && FAIL=1
    shot LiveSuggestion
  fi
  tapText "id/discoverInput" && adb shell input text "https://hnrss.org/frontpage" && adb shell input keyevent KEYCODE_ENTER
  for i in $(seq 1 15); do sleep 2; [ -n "$(find_xy '~Follow Hacker News')" ] && break; done
  if tapText "~Follow Hacker News"; then
    for i in $(seq 1 15); do sleep 2; [ -n "$(find_xy '~Following Hacker News')" ] && break; done
    crashed "live follow" && FAIL=1
    shot LiveFollowed
    tapText "Today"; sleep 8
    shot LiveToday
    tapText "Feeds"; sleep 3
    shot LiveFeeds
  else
    echo "::warning::Couldn't follow a live feed (network?)"
  fi
  # A search by name, through the feed directory
  tapText "Discover"; sleep 2
  tapText "Clear"; sleep 1
  tapText "id/discoverInput" && adb shell input text "smitten%skitchen" && adb shell input keyevent KEYCODE_ENTER
  sleep 12
  crashed "live name search" && FAIL=1
  shot LiveSearch
fi

# 10. Sync with the FreshRSS server running beside the emulator (informational)
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --es open sync
sleep 4
if tapText "~Server address"; then
  adb shell input text "http://10.0.2.2:8080"
  tapText "~Username" && adb shell input text "test"
  tapText "~API password" && adb shell input text "apitest123"
  adb shell input keyevent KEYCODE_BACK; sleep 1
  tapText "Connect"
  for i in $(seq 1 20); do sleep 2; [ -n "$(find_xy '~Syncing with')" ] && break; done
  sleep 6
  crashed "sync" && FAIL=1
  shot Sync
  adb shell input keyevent KEYCODE_BACK; sleep 2
  tapText "Feeds"; sleep 3
  shot SyncFeeds
fi

exit $FAIL
