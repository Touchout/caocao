# 在雲端容器實際執行、操作、截圖

2026-12-27 實測（Ubuntu 24.04、4 核、15 GB RAM、沒有 /dev/kvm）。**兩條路都可行。**

## Android 模擬器（`emu.sh`）：測我們的 App

```bash
tools/cloud_run/emu.sh setup     # 下載 emulator + android-30 aosp_atd x86_64，建 AVD（重建會清掉模擬器資料）
tools/cloud_run/emu.sh start     # 開機，約 4–5 分鐘
tools/cloud_run/emu.sh install   # 預設裝 out/ 裡最新的 APK（約 25 秒）
tools/cloud_run/emu.sh push      # 推遊戲資料進 App（1.2 GB，約 2 分 40 秒；改版重裝不用重推）
tools/cloud_run/emu.sh launch
tools/cloud_run/emu.sh tap 180 110          # 座標＝截圖像素（1280x720）；這是第一關
tools/cloud_run/emu.sh shot out/shots/x.png
tools/cloud_run/emu.sh stop
```

進第一關：`tap 180 110` → 等約 30 秒 → `tap 900 636`（出陣）→ 等約 60 秒 → 對話畫面，點任意處往下。

- 軟體模擬很慢：App 冷啟動 4–12 秒，點擊指令 3–4 秒。每步操作後要等，再截圖確認。
  **不能拿來判斷效能、動畫流暢度、音效**。
- 需要 `ANDROID_I_WANT_MY_TCG=yes`，否則新版 emulator 拒絕 `-accel off`。
- ATD 映像預設不畫 UI（截圖全黑），腳本會設 `debug.hwui.drawing_enabled=true`。
- 遊戲資料直接用 `adb root` 推到 App 的外部資料夾，**跳過了 App 的 SAF 匯入流程**。
  ATD 映像精簡過系統 App，匯入畫面的資料夾選擇器沒有測過。
- 日誌：`/root/cloud_run/emu/emu.log`。

## Wine（`wine.sh`）：跑原版 Ekd5.exe 做比對

```bash
tools/cloud_run/wine.sh setup    # 裝 wine（含 i386）、Xvfb、xdotool，複製遊戲到 /root/cloud_run/wine（首次裝套件要幾分鐘）
tools/cloud_run/wine.sh start    # 約 20 秒到標題畫面
tools/cloud_run/wine.sh tap 600 340          # 座標＝截圖像素（800x600）；rtap 右鍵、key Return
tools/cloud_run/wine.sh shot out/shots/x.png
tools/cloud_run/wine.sh stop
```

- **一定要用 `env -i` 的乾淨環境**：直接在 session 的 shell 跑 wine 會 `free(): invalid pointer` / segfault。腳本已處理。
- 中文字型用 Noto CJK 代替（腳本改了 Wine 登錄檔），字形和 Windows 上不同，排版比對時注意。
- 沒有音效裝置（ALSA 錯誤訊息可忽略）。
- 只驗證了標題畫面、點擊開出「環境設定」視窗；還沒有走進戰場。
- 腳本跑在原始檔的複本上，不會動到 `game/`。

## 磁碟用量

emulator 0.9 GB、system image 3.2 GB、AVD（含推進去的資料）約 1.7 GB 以上、Wine 目錄 2.7 GB，另有 wine 套件。
刪除：`rm -rf /root/android-sdk/{emulator,system-images} /root/.android/avd /root/cloud_run`。
容器重建後要重跑 `setup`。
