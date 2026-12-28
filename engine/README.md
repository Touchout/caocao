# Android 引擎

| 模組 | 內容 |
|---|---|
| `core` | 純 Kotlin（JVM）：LS12 封包、Data.e5、Hexzmap、EEX 劇本解析、戰場初始配置、簡轉繁 |
| `app` | Android App（Canvas 繪製）。不附任何原版素材，執行時讀玩家自己的遊戲檔 |
| `desktop` | 開發用：在沒有 Android 裝置的環境把戰場畫成 PNG，驗證 core |

## 建置

需要 JDK 17 以上、Android SDK（platform 35、build-tools 35），`local.properties` 寫 `sdk.dir=`。

```sh
./gradlew :app:assembleDebug                        # → app/build/outputs/apk/debug/app-debug.apk
./gradlew :core:test -Pgame=<遊戲目錄>                # 有遊戲檔時會跑整合測試（249 個劇本全部解析等）
./gradlew :desktop:run --args="<遊戲目錄> 2 out.png 119"   # S_002 戰場預覽，顯示 119 號武將的資料
./gradlew :desktop:animShots --args="<遊戲目錄> <截圖目錄> <逐格目錄> 3"   # 戰鬥演出關鍵幀
```

遊戲目錄路徑或檔名有中文時，JVM 要用 UTF-8 locale（`LC_ALL=C.UTF-8`）；路徑本身最好用 ASCII（可以建符號連結）。
Maven Central 常回 429，`settings.gradle.kts` 先走 Google 的 Maven Central 鏡像。

介面圖的改字遮罩在 `app/src/main/assets/ui/`，用 `python3 tools/make_ui_glyphs.py` 重產
（需要 `fonts-arphic-uming fonts-arphic-ukai fonts-noto-cjk-extra`）；原圖對照：
`./gradlew :desktop:uiCompare --args="<遊戲目錄> <app/src/main/assets/ui> <輸出.png>"`。

## 安裝到手機

1. 把整個遊戲資料夾放到手機上（例如「下載」資料夾），安裝 APK。
2. 打開 App，按「選擇遊戲資料夾」，選有 `Ekd5.exe` 的那一層（選到上一層也可以，會自動往下找一層）。
3. App 會把需要的檔案複製到自己的空間：`Ekd5.exe`、`*.e5`、`E5/`、`MAP/`、`RS/`、`WAV/`、`SoundTrk/`，約 1.1 GB。
   開場動畫（`*.avi`）和「修改器與修改記錄」不複製。複製完成後，手機上原本那份可以刪掉。
4. 之後關卡清單最上面的「重新匯入遊戲資料夾」可以換一份遊戲檔。

匯入先寫到暫存資料夾，全部成功才換上，中途失敗不會留下不完整的資料。
也可以手動把檔案放到 `Android/data/ccz.android/files/game/`。

## v0.7：從新遊戲開始玩

標題「新遊戲」或「讀取進度」。存檔在 `Android/data/ccz.android/files/SV/`（原版格式）。下面是 v0.4 的戰場說明。

## 目前進度（v0.4 劇本）

- 關卡清單（名稱來自 Imsg.e5）；選遊戲資料夾自動匯入
- 進入戰場時執行戰場劇本的開戰處理：配置依劇本條件決定，戰前對話（頭像、名字、繁體台詞）逐句點擊，
  選擇題／是非題，劇本移動武將有走路動畫
- 之後可以操作：點武將看資料與移動範圍；點我軍再點範圍內的格子移動；右上角「結束回合」
- 簡化：還沒有回合流程、戰場事件、敵軍行動和戰鬥；我軍空格暫時用 0–19 號武將補；頭像與等級是 Data.e5 預設值
