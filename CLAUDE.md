# 曹操傳 Android 移植研究

## 目標
在本機/VM 環境研究《三國志曹操傳》（目前手上的版本是社群改版「新改曹操傳 6.6 修正版」）的檔案格式與遊戲邏輯，
再寫一個 Android 版引擎，執行時讀取玩家自己的遊戲資料檔。

## 規則
- **成品（Android App）的所有文字一律用繁體中文。** 遊戲原始資料是 GBK、簡繁混用，顯示前要轉成繁體（台灣用字）。
- 遊戲原始檔（exe、*.e5、*.eex、圖片、音樂）只放在 `game/`，**不進 git**（見 `.gitignore`）。repo 只放工具、文件和引擎程式碼。
- 匯出結果放 `out/`，同樣不進 git。
- 每分析完一種格式，就更新 `docs/formats.md`：檔名、用途、header、record 結構、已知/未知欄位、驗證方式。
- 跨 Session 的進度記在 `docs/progress.md`。

## 新 session 開始時
1. 讀 `docs/progress.md`（目前狀態、路線圖、進行中的步驟、決策紀錄）和 `docs/methodology.md`（怎麼確認跟原版一樣），
   需要細節再看 `docs/formats.md`、`docs/battle.md`、`docs/script.md`。
2. 跑 `tools/setup_vm.sh` 重建環境：下載解壓遊戲檔、Python 套件、angr venv、Android SDK、產生 `out/`。
   遊戲檔來自使用者的 Google Drive（`tools/fetch_game.sh`），檔案要開「知道連結的人都能檢視」，下載不到就請使用者打開分享。
3. 從 `docs/progress.md` 的「進行中」接著做。

## 工作慣例
- **不推測原版行為**：先在 exe 找到對應函式、讀懂、寫進文件，再實作，並用 `docs/methodology.md` 的比對方法確認跟原版一致。
  真的找不到才推測，而且要標明。
- 每完成一個步驟：更新 `docs/progress.md`（勾選、寫下發現與決策），commit 並 push。不要累積到最後才寫。
- 新發現的格式寫進 `docs/formats.md`，戰鬥／引擎邏輯寫進 `docs/battle.md`，位址用 VA（image base 0x400000）。
- 每版 App 出 APK（`out/caocao-<版本>-debug.apk`）傳給使用者實機測試。
- **每版出 APK 時同步更新 `docs/features.md`**（有／新增／簡化／還沒有、測試重點、下一版預定），隨 APK 一起傳給使用者對照測試。

## 模型分工與省 token（使用者 2026-12-27 要求，試行中）
- **Opus（主對話）只做規劃、架構、關鍵推理**：讀原版函式、決定怎麼移植、拆工作、審查結果。
- **實作、寫程式、跑測試、大量輸出的工作交給 Sonnet 子代理**（Agent 工具，`model: sonnet`）：給它明確的檔案、函式位址、
  驗收條件（哪個測試要過），回報只要結論與數字，不要整段輸出。
- 子代理卡住（同一問題兩輪沒進展、比對不一致找不到原因）才回到 Opus 推理；由模型自己判斷。
- **控制 context**：大量輸出（反組譯、測試報表、向量）交給子代理或寫進檔案再取摘要；交接資訊隨時寫進 `docs/progress.md`，
  讓新對話隨時能接手。需要換新對話時先寫好交接再說明。
- **畫面回報**：模型自己檢查用數值比對 + 少量靜態截圖（`:desktop:run` 預覽）；只有需要使用者判斷手感（攻擊、走位）時才錄短動畫。
- **統計 token**：每版做完跑 `python3 tools/token_usage.py --since <開始時間>`，依模型記進 `docs/progress.md`「token 用量」。

## 引擎
`engine/`（Kotlin）：`core` 純 JVM 邏輯、`app` Android、`desktop` 預覽工具。建置方式見 `engine/README.md`。
VM 上的遊戲目錄有 ASCII 符號連結 `game/ccz66`，跑 Gradle 時用它。

## 階段
1. 盤點檔案：分類圖像、地圖、角色資料、事件腳本、音樂，各自用什麼格式。
2. 逆向格式：寫解析/匯出工具（`tools/`，Python），圖片轉 PNG、資料轉 JSON、腳本轉可讀指令序列。
3. 拆解遊戲邏輯：從 exe 和腳本整理出戰鬥公式、AI、事件系統、存檔格式。
4. 建引擎：Godot 或 Kotlin 寫 Android 版，執行時讀原始資料檔，UI 改成觸控操作。
5. 驗證：逐關比對原版行為。

每完成一個階段，先把成果交給使用者確認再往下做。
