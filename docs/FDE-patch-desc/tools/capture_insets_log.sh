#!/usr/bin/env bash
#
# Capture the desktop window inset diagnostics for one app.
#
#   ./capture_insets_log.sh <label> [package]
#
# Examples:
#   ./capture_insets_log.sh douban com.douban.frodo
#   ./capture_insets_log.sh bilibili_search tv.danmaku.bili
#
# It enables the DesktopInsets log tag, force stops the app so the process reads
# the tag, clears the log, waits for you to drive the app, then writes:
#
#   logs/<label>.log            the DesktopInsets lines
#   logs/<label>.zip            cmd window dump-visible-window-views
#   logs/<label>.windows.txt    dumpsys window windows (flags, insets sources)
#
# Environment: ADB (default adb), SERIAL (default: the only device), OUTDIR (default logs).
set -u

label="${1:-}"
package="${2:-}"
if [ -z "$label" ]; then
    echo "usage: $0 <label> [package]" >&2
    exit 1
fi

adb="${ADB:-adb}"
if [ -n "${SERIAL:-}" ]; then
    adb="$adb -s $SERIAL"
fi
outdir="${OUTDIR:-logs}"
mkdir -p "$outdir"

# Log.isLoggable() reads log.tag.<tag>, not persist.log.tag.<tag>, and the result
# is cached per process: set it before the app process starts.
$adb shell setprop log.tag.DesktopInsets DEBUG

if [ -n "$package" ]; then
    $adb shell am force-stop "$package" >/dev/null 2>&1
    sleep 1
    $adb shell monkey -p "$package" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
    sleep 3
fi

$adb shell logcat -c
echo "== $label: 操作应用（首页 / 二级页 / 搜索页 / 横屏 / 最大化 / 全屏）"
echo "== 操作完成后按回车结束采集"
read -r _

$adb logcat -d -s DesktopInsets > "$outdir/$label.log"
$adb shell cmd window dump-visible-window-views > /sdcard/insets_wv.zip
$adb pull /sdcard/insets_wv.zip "$outdir/$label.zip" >/dev/null 2>&1
$adb shell dumpsys window windows > "$outdir/$label.windows.txt"
$adb shell rm -f /sdcard/insets_wv.zip >/dev/null 2>&1

lines=$(wc -l < "$outdir/$label.log")
echo "== 写入 $outdir/$label.log ($lines 行)"
if [ "$lines" -eq 0 ]; then
    echo "== 警告：没有抓到日志。检查 1) log.tag.DesktopInsets 是否生效"
    echo "           2) 应用是否在设置 tag 之前就已启动（先 force-stop 再打开）"
fi
