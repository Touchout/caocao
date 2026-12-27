#!/usr/bin/env bash
# 在沒有 KVM 的雲端容器跑 Android 模擬器（純軟體模擬）。用法見同目錄 README.md。
#   emu.sh setup | start | install [apk] | push | launch | tap X Y | swipe X1 Y1 X2 Y2 [ms] | back | shot [檔名] | stop
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
export ANDROID_SDK_ROOT=${ANDROID_SDK_ROOT:-/root/android-sdk}
export ANDROID_HOME=$ANDROID_SDK_ROOT ANDROID_AVD_HOME=/root/.android/avd
export ANDROID_I_WANT_MY_TCG=yes   # 沒有 KVM 時，新版 emulator 要這個才肯用軟體模擬
ADB="$ANDROID_SDK_ROOT/platform-tools/adb -s emulator-5554"
IMG="system-images;android-30;aosp_atd;x86_64"
RUN=/root/cloud_run/emu
SHOTS=$ROOT/out/shots
APPDIR=/data/media/0/Android/data/ccz.android/files

sh_() { $ADB shell "$@"; }

setup() {
  local tools=$ANDROID_SDK_ROOT/cmdline-tools/latest/bin
  { yes || true; } | "$tools/sdkmanager" --sdk_root="$ANDROID_SDK_ROOT" emulator "$IMG" >/dev/null
  echo no | "$tools/avdmanager" create avd -n caocao -k "$IMG" --force >/dev/null
  cat >>"$ANDROID_AVD_HOME/caocao.avd/config.ini" <<C
hw.lcd.width=1280
hw.lcd.height=720
hw.lcd.density=240
hw.ramSize=3072
disk.dataPartition.size=6G
hw.keyboard=yes
C
}

start() {
  mkdir -p "$RUN"
  local t0=$(date +%s)
  setsid nohup "$ANDROID_SDK_ROOT/emulator/emulator" -avd caocao -port 5554 -no-window -no-audio -no-boot-anim \
    -accel off -gpu swiftshader_indirect -no-snapshot -cores 4 >"$RUN/emu.log" 2>&1 </dev/null &
  local pid=$!
  until [ "$(timeout 20 $ADB shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do
    kill -0 $pid 2>/dev/null || { tail -5 "$RUN/emu.log" >&2; exit 1; }
    [ $(($(date +%s) - t0)) -lt 580 ] || { echo "超過 580 秒還沒開完機，見 $RUN/emu.log" >&2; exit 1; }
    sleep 5
  done
  # ATD 映像預設不畫 UI，截圖會全黑
  sh_ setprop debug.hwui.drawing_enabled true
  echo "開機完成，$(($(date +%s) - t0)) 秒"
}

push() {
  $ADB root >/dev/null; sleep 5; $ADB wait-for-device
  sh_ "[ -d $APPDIR ]" || launch   # 讓系統先建好 App 的外部資料夾
  sh_ "rm -rf $APPDIR/game && mkdir -p $APPDIR/game"
  (cd "$ROOT/game/ccz66" && for f in Ekd5.exe *.e5 E5 MAP RS WAV SoundTrk SV; do $ADB push "$f" "$APPDIR/game/" >/dev/null; done)
  sh_ "chown -R \$(stat -c %u:%g $APPDIR) $APPDIR/game; chmod -R ug+rwX $APPDIR/game; restorecon -R $APPDIR"
}

launch() {
  sh_ setprop debug.hwui.drawing_enabled true
  sh_ am force-stop ccz.android
  sh_ am start -W -n ccz.android/.MainActivity | grep -E "Status|TotalTime"
}

case ${1:-} in
  setup) setup ;;
  start) start ;;
  install) $ADB install -r "${2:-$(ls -t "$ROOT"/out/*.apk | head -1)}" ;;
  push) push ;;
  launch) launch ;;
  tap) sh_ input tap "$2" "$3" ;;
  swipe) sh_ input swipe "$2" "$3" "$4" "$5" "${6:-500}" ;;
  back) sh_ input keyevent BACK ;;
  shot) mkdir -p "$SHOTS"; out=${2:-$SHOTS/cloud-android-$(date +%H%M%S).png}; $ADB exec-out screencap -p >"$out"; echo "$out" ;;
  stop) $ADB emu kill >/dev/null ;;
  *) sed -n 2,3p "$0"; exit 2 ;;
esac
