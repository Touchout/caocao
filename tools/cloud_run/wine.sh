#!/usr/bin/env bash
# 用 Wine + Xvfb 在雲端容器執行原版 Ekd5.exe。用法見同目錄 README.md。
#   wine.sh setup | start | tap X Y | dtap X Y | key KEY | shot [檔名] | stop
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
W=${CCZ_WINE_DIR:-/root/cloud_run/wine}
DISP=${CCZ_DISPLAY:-:99}
SHOTS=$ROOT/out/shots
# Wine 9 的 32 位元程式在這個容器的完整環境變數下會一啟動就 crash（free(): invalid pointer），
# 所以一律用 env -i 給乾淨的環境。
wenv() { env -i HOME=/root PATH=/usr/bin:/bin DISPLAY="$DISP" WINEPREFIX="$W/prefix" WINEDEBUG=-all LANG=zh_CN.UTF-8 "$@"; }
xdo() { DISPLAY="$DISP" xdotool "$@"; }

setup() {
  if ! command -v wine >/dev/null || ! dpkg -s wine32:i386 >/dev/null 2>&1; then
    dpkg --add-architecture i386
    apt-get update -q
    DEBIAN_FRONTEND=noninteractive apt-get install -y -q wine wine32:i386 wine64 xvfb xdotool imagemagick fonts-noto-cjk locales
  fi
  locale-gen zh_CN.UTF-8 >/dev/null
  mkdir -p "$W"
  # 複製一份遊戲（約 1.5 GB），原版會寫存檔，不能動 game/ 裡的原始檔
  [ -f "$W/game/Ekd5.exe" ] || cp -rL "$ROOT/game/ccz66" "$W/game"
  xstart
  wenv wineboot -i >/dev/null 2>&1
  # 沒有 SimSun 等中文字型，選單會變方框；指到 Noto CJK
  local reg=$W/fonts.reg
  {
    printf 'REGEDIT4\r\n\r\n[HKEY_CURRENT_USER\\Software\\Wine\\Fonts\\Replacements]\r\n'
    for f in SimSun NSimSun "MS Shell Dlg" "MS Shell Dlg 2" "MS Sans Serif" Tahoma System Fixedsys; do
      printf '"%s"="Noto Sans CJK SC"\r\n' "$f"
    done
    printf '"\xcb\xce\xcc\xe5"="Noto Sans CJK SC"\r\n'
  } > "$reg"
  wenv wine regedit "$reg" >/dev/null 2>&1
  wenv wineserver -w
}

xstart() {
  if ! DISPLAY="$DISP" xdotool getmouselocation >/dev/null 2>&1; then
    mkdir -p "$W"
    setsid nohup Xvfb "$DISP" -screen 0 800x600x24 >"$W/xvfb.log" 2>&1 </dev/null &
    echo $! > "$W/xvfb.pid"
    sleep 2
  fi
}

case ${1:-} in
  setup) setup ;;
  start)
    xstart
    cd "$W/game"
    setsid nohup env -i HOME=/root PATH=/usr/bin:/bin DISPLAY="$DISP" WINEPREFIX="$W/prefix" WINEDEBUG=-all LANG=zh_CN.UTF-8 \
      wine explorer /desktop=ccz,800x600 Ekd5.exe >"$W/wine.log" 2>&1 </dev/null &
    sleep "${CCZ_WAIT:-20}"
    pgrep -f '^Ekd5\.exe' >/dev/null && echo "Ekd5.exe 執行中" || { echo "啟動失敗，見 $W/wine.log" >&2; exit 1; } ;;
  # 原版是老遊戲，按下和放開要分開並停一下才收得到
  tap) xdo mousemove "$2" "$3" sleep 0.3 mousedown 1 sleep 0.2 mouseup 1 ;;
  rtap) xdo mousemove "$2" "$3" sleep 0.3 mousedown 3 sleep 0.2 mouseup 3 ;;
  key) xdo key "$2" ;;
  shot) mkdir -p "$SHOTS"; out=${2:-$SHOTS/cloud-wine-$(date +%H%M%S).png}; DISPLAY="$DISP" import -window root "$out"; echo "$out" ;;
  stop)
    wenv wineserver -k || true
    [ -f "$W/xvfb.pid" ] && kill "$(cat "$W/xvfb.pid")" 2>/dev/null && rm "$W/xvfb.pid" || true ;;
  *) sed -n 2,3p "$0"; exit 2 ;;
esac
