# 鯨魚鍵盤 v1.0.0 設計卡

> 用戶鐵則：先設計後動筆。本卡寫完才准動程式碼。第一版只求「可裝、可打字、拼音準、語音鍵看得到點得到」，不做花俏功能。

## 0. M3E 最高優先級（2026-12-09 00:45 用戶補令，立即納入第一版）

界面風格一律用最新 M3E（Material 3 Expressive），全部設計都要用最新穎的、以及在 M3E 裡最受歡迎的那套。標準以 `~/workspace/beta-m2e-project/MEMORY.md`（Beta v1.0.0 獲用戶總體認可的樣板底子）為準，先讀再動手，API 先對 material3 1.5.0 原始碼再寫，不憑記憶寫 import。

| 項目 | 標準 |
| --- | --- |
| 版本 | Compose BOM **2026.11.01**，material3 **1.5.0**，Compose 1.13.0，Kotlin 2.5.0 為參考。本專案現有 Kotlin 2.4.0／AGP 9.1.1／BOM 2025.11.01；若與 1.5.0 衝突，**先以能編過＋1.5.0 為準**，衝突處記下來回報，不擅自降版 |
| 主題 | `MaterialExpressiveTheme` + `MotionScheme.expressive()`，活潑彈簧動效 |
| 顏色 | 只用 `lightColorScheme()`／`darkColorScheme()`；色值只許出現在 Theme.kt 調色盤裡，UI 程式碼不許手寫 `Color(0x…)` |
| 形狀 | 只用 `MaterialTheme.shapes.*` token（small／medium／large／extraLarge／extraExtraLarge），不許手寫 dp 圓角 |
| 按鈕 | 全傳 `ButtonDefaults.shapes()`；忙碌態用 `LoadingIndicator`；按鈕組用官方 `ButtonGroup`（`overflowIndicator` 必須顯傳），不手寫選中態動畫 |
| 按壓 | 按壓 0.97 縮放＋回彈 |
| 頁面轉場 | 進場右滑入、退場右滑出 |
| 膠囊切換 | 平滑滑動約 300ms，不跳變 |
| 震動 | 統一走單一入口（見 §4.8）：輕點 CLICK、切換 TICK、長按 HEAVY_CLICK、成功雙跳、失敗兩下重，並有關總開關 |
| Compose 頁面 | 大標題＋分組卡（組內卡留 4dp 小縫連成一組，外角大圓角、相接內角小而平，組上加小字分組標題），每行左圖標＋標題＋副文案＋右箭頭；開關用官方 Switch，必須真生效、重啟後保持；每頁必須可滾動到底、長文字換行不截斷，不許純色背板加幾行文字湊數 |
| 鍵盤本體 | 雖是傳統 View 不是 Compose，也要盡量貼 M3E：按鍵形狀、配色、按壓回饋走 M3E token 與動效精神，不得手畫仿製品 |
| 雙區架構 | 設定頁等主題區跟全局主題；鍵盤本體是功能區，跟全局主題走（深色／淺色跟全局），不另開一套主題 |

**舊卡違反處已修正**：舊 §2「沿用 HeliBoard 主題系統」已改為本節 M3E 主題；舊 §5「按鍵 100ms 淡入、FastOutSlowIn」已改為按壓 0.97 縮放＋彈簧回彈＋`MotionScheme.expressive()`；舊 §4「輕震動依系統設定」已改為統一震動入口；設定頁／關於頁已補分組卡規格（見 §4.7）。

## 0. 產品定位

| 項目 | 內容 |
| --- | --- |
| App 名 | 鯨魚鍵盤 |
| applicationId | `com.tuxun.keyboard`（若 GitHub／Play 衝突，改 `com.tuxunwhale.keyboard`，並在 CHECKPOINT 記下） |
| 版本 | v1.0.0（versionCode 10000，versionName `1.0.0`） |
| 底子 | HeliBoardPlus 快照（GPL-3.0，HeliBoard／OpenBoard／AOSP LatinIME 血統），本地 `~/workspace/tuxun-keyboard-project/` |
| 圖標 | 3 號：氣泡＋鍵盤（`imagine_media/media-generation-input-method-icon-3-speech-key-0-*.webp`，1600×1600） |
| 目標用戶 | 用戶本人＋一般中文用戶；日常用仍是 Gboard，這是自己做著玩／給別人用的作品 |
| 語言 | 預設中文（簡體拼音）＋英文；介面中文優先 |

## 1. 底子現況檢查（2026-12-09 實地核對，非憑印象）

- **26 鍵 QWERTY 拼音已在**：`app/src/main/assets/layouts/main/qwerty.txt`（q w e r t y / a s d f g h j k l / z x c v b n m 三行）；`app/src/main/res/xml/method.xml` 有 `zh_CN` 子類型，`languageTag="zh-CN"`，`KeyboardLayoutSet=MAIN:qwerty,CombiningRules=zh_pinyin`。另有 `zh_TW` 注音（`MAIN:bopomofo`），第一版保留但不主推。
- **拼音轉簡體已內建**：`app/src/main/java/helium314/keyboard/latin/chinese/` 有 `PinyinEngine`（QWERTY 漢語拼音、無聲調，ü 用 v 輸入）、`ChineseComposer`、`ChineseInputHandler`；`app/src/main/assets/chinese/pinyin_simp.dict` 14 MB（rime-ice，GPL-3.0）＋`zhuyin_trad.dict` 5.7 MB（libchewing-data，LGPL-2.1）。第一版只留拼音詞典在預設路徑，注音詞典保留檔案但不主推。
- **語音鍵骨架已在，但不是內建辨識**：語音是 AOSP LatinIME 的 Google 語音寫法（Apache-2.0，協議允許拿）。`InputAttributes.java:106`：`mShouldShowVoiceInputKey = !noMicrophone`，其中 `noMicrophone` 包含密碼欄、Email 欄、指定不顯示、以及 `RichInputMethodManager.isShortcutImeReady()` 為假。`isShortcutImeReady`＝系統裡有可用的語音輸入法（shortcut IME，通常是 Google 語音輸入）才為真。`SuggestionStripView.kt:501 updateVoiceKey()` 依此顯示／隱藏工具列上的語音鍵（`ToolbarKey.VOICE`，`KeyCode.VOICE_INPUT = -233`，預設工具列 `SETTINGS, VOICE, CLIPBOARD, UNDO, REDO, …`）。點語音鍵是叫系統語音 IME 來辨識、把文字回傳，不是本 App 自己聽音辨識。**第一版驗收只驗「語音鍵看得到、點得到、會叫出系統語音」；在大陸連不上 Google 伺服器、辨識失敗，是已知限制，寫進已知問題，不在 CI 裡假裝驗過，留待後續離線語音。**
- **圖標現況**：現有 `mipmap-*/ic_launcher*.png` 是 HeliBoard 原圖標＋`mipmap-anydpi-v26/ic_launcher.xml` adaptive-icon。第一版全部換成 3 號圖（見 §5）。
- **CI 現況**：`.github/workflows/build-debug-apk.yml` 用 JDK 17，與 README「要 JDK 21」矛盾；`build.gradle.kts` 寫 `sourceCompatibility Java 17` 但上游要求 JDK 21 才能編。第一版 CI 必須改成 JDK 21＋NDK 28.0.13004108，否則編不過。

## 2. 鍵盤 UI 佈局／層級

由上到下（直式，預設高度，不可再擠壓）：

```
┌──────────────────────────────────┐
│ 候選詞條（Suggestion Strip）       │  ← 中文：拼音＋候選字；英文：聯想詞
│  ┌────┬────┬────┬────┬────┐      │
│  │麥克風│設定│剪貼簿│復原│… │      │  ← 工具列（Toolbar），語音鍵在其中
│  └────┴────┴────┴────┴────┘      │
│  q w e r t y u i o p           │  ← 第 1 行（26 鍵）
│   a s d f g h j k l            │  ← 第 2 行
│  ↑ z x c v b n m  ⌫            │  ← 第 3 行（Shift＋刪除）
│  123 🌐   空格    。 ⏎          │  ← 底行（符號／語言切換／空格／句號／Enter）
└──────────────────────────────────┘
```

- 層級：`LatinIME`（InputMethodService）→ `MainKeyboardView` → `SuggestionStripView`（候選＋工具列）→ 各 `Keyboard`（qwerty／symbols／number）。設定頁是獨立的 Compose Activity（`SettingsActivity`，Material 3）。
- 長文字、候選詞過多時：候選詞條可左右滑動，不截斷、不需橫向滑動鍵盤本體；設定頁每一頁都必須能垂直滑到底（用戶多次抓到的通病）。
- 顏色：M3E（見 §0）：`MaterialExpressiveTheme`＋`MotionScheme.expressive()`，`lightColorScheme()`／`darkColorScheme()` 調色盤放 Theme.kt，動態顏色（Material You）優先、夜間自動切深色；第一版不另畫新主題，只把 App 名、圖標、預設語言換掉。UI 程式碼不許手寫色值，形狀只用 `MaterialTheme.shapes.*` token。

## 3. 全部狀態

| 狀態 | 畫面 | 說明 |
| --- | --- | --- |
| 空閒／英文打字 | 候選詞條顯示英文聯想詞；語音鍵顯示（非密碼欄時） | 26 鍵正常出字母 |
| 拼音輸入中 | 候選詞條上方顯示拼音串（如 `nihao`），下方列候選字（你好／你號／…），首選高亮 | 按數字／點候選字上屏；按空格上首選；按 `'` 分音節 |
| 候選詞無結果 | 候選詞條顯示拼音原文，可直接上屏原文 | 不彈錯誤、不閃退 |
| 語音可用的文字欄 | 工具列麥克風圖標可見、可點 | 點後叫系統語音 IME |
| 語音中 | 系統語音介面接管（本 App 不自畫波形）；鍵盤退到背景 | 辨識結果回傳後直接插進文字欄 |
| 語音失敗／無網路 | 系統語音介面自己報錯（本 App 不另彈窗）；鍵盤恢復原狀，剛打的字還在 | 不丟失已輸入內容；大陸連不上 Google 是已知限制，見 §1 |
| 語音不可用（無系統語音 IME／密碼欄／Email 欄） | 麥克風鍵隱藏 | 不顯示灰掉的死按鈕（死控件是用戶抓過的通病） |
| 密碼欄 | 無候選詞、無語音鍵、無學習 | 不記錄、不聯想 |
| 符號／數字鍵盤 | 點 `123` 切換，點 `ABC` 回來 | 層級與主鍵盤一致 |
| 橫屏 | 鍵盤壓矮、候選詞條仍在上方 | 全部按鍵仍可點到，不被遮住 |

## 4. 互動流程與回饋

1. **打拼音**：點 `n i h a o` → 候選詞條即時出 `你好` 在首位 → 點候選字或按空格上屏 → 候選詞條清空，回到英文聯想。回饋：按鍵彈出字母（popup）、震動走統一入口（見 §4.8 輕點 CLICK）、按鍵音（依設定）。
2. **選詞**：候選字左右滑找更多 → 點一下上屏。回饋：被點的候選字短暫高亮。
3. **刪字**：點 `⌫` 刪一字；長按連刪；滑動刪除（Simple 的做法，第一版保留 HeliBoard 原有手勢）。回饋：震動＋候選詞即時更新。
4. **語音**：點工具列麥克風 → 系統語音介面彈出 → 說話 → 文字回填。回饋：麥克風鍵按下態；系統語音失敗時回到鍵盤，不丟字。
5. **切換語言／符號**：點地球／`123` 切換。回饋：鍵盤整體切換，候選詞條跟著換。
6. **剪貼簿**：點工具列剪貼簿 → 列出最近複製 → 點一下貼上。第一版只留基礎剪貼簿（本機、不上傳）。
7. **進設定**：點工具列設定或桌面圖標 → 設定頁（Material 3 Expressive Compose）。版式按 M3E 樣板：大標題＋分組卡（組內卡留 4dp 小縫連成一組，外角大圓角、相接內角小而平，組上加小字分組標題），每行左圖標＋標題＋副文案＋右箭頭；開關用官方 Switch，必須真生效、重啟後保持；每頁必須可滾動到底、長文字換行不截斷。第一版設定只留：語言（中文拼音預設開）、主題、震動／聲音、剪貼簿開關、關於頁。關於頁同款分組卡，要有 App 名、版本、圖標、開源致謝（見 §6），不許純色背板加幾行文字湊數。

### 4.8 震動（統一入口，M3E 樣板）

震動統一走單一入口（新增 `Haptics` 工具，參考 Beta 的 `ui/Haptics.kt`）：輕點 CLICK、切換 TICK、長按 HEAVY_CLICK、成功雙跳、失敗兩下重；並有關總開關（設定頁可關，關了全 App 都不震）。按鍵、開關切換、選詞成功、語音失敗各自對號入座，不許各處自己調震動。預定義震動強度只在 Android 31+，以下降級成普通一次性震動。

## 5. 動畫（M3E 官方動效，不手造）

- **主題動效**：全 App 用 `MotionScheme.expressive()` 活潑彈簧動效；優先用官方組件自帶的動效，不自造。
- **按鍵**：按下即顯示字母彈出（AOSP 原有 popup），放開即消失；按壓 0.97 縮放＋回彈（M3E 樣板），不用自訂彈簧曲線。
- **候選詞切換**：候選詞條內容變化用淡入淡出（M3 `fadeThrough` 概念），不閃爍、不跳動。
- **工具列展開／收起**：200ms 展開／收起，圖標淡入。
- **頁面轉場（設定頁／關於頁）**：進場右滑入、退場右滑出；膠囊切換平滑滑動約 300ms，不跳變。
- **鍵盤出現／消失**：跟系統輸入法視窗動畫走，不自加全屏動畫。
- **語音**：本 App 不自畫波形動畫，語音中狀態交給系統語音介面，避免兩套動畫打架。
- 設定頁用 Compose Material 3 Expressive 官方組件＋官方轉場，不手畫仿製品；按鈕全傳 `ButtonDefaults.shapes()`，忙碌態用 `LoadingIndicator`，按鈕組用官方 `ButtonGroup`（`overflowIndicator` 必須顯傳）。

## 6. 改名、圖標、協議

- App 名 `鯨魚鍵盤`：改 `app/src/main/res/values/donottranslate.xml` 的 `english_ime_name`（目前 `Heliboard+`），以及設定頁標題、關於頁。
- 包名 `com.tuxun.keyboard`：改 `app/build.gradle.kts` 的 `applicationId` 與 `namespace`（目前 `helium314.keyboard.latin` 僅為代碼 namespace，applicationId 才是安裝身份，兩者都要對齊到新包名）；provider authority 由 `variant.applicationId` 衍生，已有邏輯會自動跟著變，不用硬寫。備份規則（`backup_rules.xml`／`data_extraction_rules.xml`）跟著包名走，不用手改內容。
- 圖標：3 號 webp（1600×1600）轉 PNG：mdpi 48、hdpi 72、xhdpi 96、xxhdpi 144、xxxhdpi 192，`ic_launcher.png`＋`ic_launcher_round.png`（圓形裁切）各一份；**刪除 `mipmap-anydpi-v26/ic_launcher.xml` 與 `ic_launcher_round.xml`**，讓系統直接用 PNG，不走 adaptive-icon XML。**絕不在 App 內用 `painterResource(R.mipmap.ic_launcher)` 載圖標**（會把 adaptive-icon XML 當點陣圖載而閃退，2026-11-22 TuxunDown 前例）；關於頁若要顯示圖標，用 drawable-nodpi 的點陣圖副本。
- 協議：保留 `LICENSE`（GPL-3.0）、`LICENSE-Apache-2.0`、`LICENSE-CC-BY-SA-4.0`，不得刪；README 與關於頁保留對 HeliBoard／OpenBoard／AOSP LatinIME／Simple Keyboard／Indic Keyboard／FlorisBoard 的致謝，改名只改「這是誰的分支」，不抹原作者。公開文字（README、Release notes、關於頁）**絕不提 Muse 或 AI 做的**。

## 7. 第一版功能做減法（只留要的）

保留：26 鍵拼音（中文簡體預設）、候選詞、Google 語音（AOSP 寫法，系統語音 IME）、基本設定、基礎剪貼簿、主題（Material You／深色）、符號／數字鍵盤。

拿掉／關掉（第一版不需要，且每刪一項都要能編過，刪完即編，不准一次全刪再賭）：
- Emoji Kitchen 下載（約 1.7 GB 下載、gstatic 連線、`EmojiKitchenProvider`／`EmojiKitchenDownloadJob`、INTERNET 權限若只為它而留則一併評估；拼音不需要它）。
- Apple-style emoji 下載。
- 手勢滑行（Glide typing）閉源庫：本來就沒內含（上游註明 library not included），第一版不接，設定裡關掉／藏起來。
- 多餘語言包：只留中文（拼音／注音）、英文；其餘語言的 `.dict`（`assets/dicts/main_*.dict`）與 `method.xml` 子類型可留檔案但預設不啟用，減體積時再分批刪，刪前先確認 CI 編得過。
- 姿勢數據收集（Gesture data）相關設定／上傳：第一版關掉。

不刪：拼音詞典（`pinyin_simp.dict`）、候選詞邏輯、剪貼簿基礎、設定頁骨架。

## 8. 驗收（用戶真機要驗的）

- [ ] 裝得上，圖標是 3 號氣泡＋鍵盤，App 名是鯨魚鍵盤
- [ ] 預設就是中文拼音 26 鍵，打 `nihao` 候選首位是 `你好`，空格上屏
- [ ] 打 `shijie` 能出 `世界`，`' ` 分音節可用
- [ ] 一般文字欄看得到麥克風鍵，點了會叫出系統語音；密碼欄看不到麥克風鍵
- [ ] 語音在大陸的實際效果（連不連得上 Google）由用戶真機驗，不在 CI 假裝驗過
- [ ] 設定頁每一頁都能滑到底，關於頁有版本號與致謝
- [ ] 剪貼簿點了能貼上
- [ ] M3E：設定頁／關於頁是大標題＋分組卡（不是純色背板加幾行字），開關真生效、重啟後保持；按壓有 0.97 縮放回彈感；頁面進場右滑入、退場右滑出
- [ ] M3E：UI 程式碼沒有手寫色值／手寫 dp 圓角（色值只在 Theme.kt 調色盤裡）

## 9. 已知問題（先記下，不停擺）

1. 語音在大陸可能連不上 Google 伺服器（Gboard 語音同款問題），第一版不解，後續再做離線語音。
2. HeliBoardPlus 在個人 Gitea、無 release、無版本號，跟進本體 4.3-beta2；第一版以本地快照為準，versionName 直接寫 `1.0.0`。
3. 本機 Gradle daemon 在此 VM 常起不來，第一版走 GitHub Actions 編譯（JDK 21＋NDK 28.0.13004108），不用硬拚本機。
4. 包名 `com.tuxun.keyboard` 若被佔用，改 `com.tuxunwhale.keyboard`。
5. M3E 版本衝突：本專案現有 Kotlin 2.4.0／AGP 9.1.1／BOM 2025.11.01，與樣板表（BOM 2026.11.01、material3 1.5.0、Compose 1.13.0、Kotlin 2.5.0）可能衝突；先以能編過＋1.5.0 為準，衝突處記下來回報，不擅自降版。JDK 仍是 21（CI 已定），與 Beta 用的 JDK 25 不同，不要混用。
