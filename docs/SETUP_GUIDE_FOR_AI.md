# 誤入騎圖 新手設定指南（丟給 ChatGPT 就能一步一步完成）

這份文件給**沒寫過程式、沒用過 Google Cloud 的新手**。  
你可以自己照著做。也可以整份丟給 ChatGPT，讓它帶你做。

---

## 給 ChatGPT / OpenAI 的提示詞

打開 ChatGPT。上傳本檔案（或整份複製貼上）。再貼上下面這段話：

```text
我是零基礎新手，想在自己的電腦設定「誤入騎圖」（Android 機車導航 App），並安裝到手機。
請依照我提供的《SETUP_GUIDE_FOR_AI.md》當我的一對一教練：
1. 用白話的繁體中文。遇到專業名詞，用一句話解釋。
2. 一次只教我「一個小動作」。等我回覆「做好了」或貼上錯誤訊息，才進下一步。
3. API 名稱、欄位、指令一律照文件裡的「給 AI 讀的精確設定表」，不要猜、不要改名。
4. 不要叫我把 API Key、密碼、權杖或信用卡號貼給你。要我貼畫面或檔案內容時，先提醒我遮掉這些。
5. 先帶我確認本專案的實際套件名稱（做法在步驟 3）。
6. Google Cloud 畫面和文件不一樣時，請直接告訴我，再依我描述的畫面帶路。
現在請先打招呼，問我用 Windows 還是 macOS / Linux，以及手機和傳輸線準備好了沒。
```

> ⚠️ **不要把你的 API Key 貼進任何 AI 對話。** 請將 Key 輸入 App 設定頁。

---

## 開始前：先準備好這些

- 一台電腦（Windows、macOS 或 Linux）。
- 一支 Android 手機（Android 8.0 以上）和可傳資料的 USB 線。
- 安裝 [Android Studio](https://developer.android.com/studio)。第一次開啟時，照預設安裝 Android SDK。
- 誤入騎圖 專案資料夾。本文範例放在 `C:\Projects\MotoNav`（macOS / Linux 為 `~/Projects/MotoNav`）。
- 用 Android Studio 開啟專案一次，等右下角的下載跑完。

**打開終端機並切到專案資料夾：**

```powershell
# Windows PowerShell
cd C:\Projects\MotoNav
```

```bash
# macOS / Linux
cd ~/Projects/MotoNav
```

如果指令回報找不到 `JAVA_HOME` 或 `adb`，先執行這兩行（只對目前這個視窗有效）：

```powershell
# Windows PowerShell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:Path += ";$env:LOCALAPPDATA\Android\Sdk\platform-tools"
```

```bash
# macOS（Linux 請改成你的 Android Studio 與 SDK 路徑）
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export PATH="$PATH:$HOME/Library/Android/sdk/platform-tools"
```

---

## 白話 5 步驟

### 步驟 1：申請 Google Cloud 帳號與 API Key

API Key 就像「你專屬的通行證」。App 用它向 Google 要地圖和路線。

1. 前往 [Google Cloud Console](https://console.cloud.google.com/)，用 Google 帳號登入。
2. 點左上角專案選單 →「新增專案」。名稱例如 `MotoNav-Personal`。
3. 依畫面啟用帳單。需要綁一張付款卡。
4. 左側選單「API 和服務」→「憑證」→「建立憑證」→「API 金鑰」。
5. 複製產生的金鑰，存在自己安全的地方。

**費用：** 個人自用多在免費額度內，月費預估 **US$0**。  
這是預估，不是保證。免費額度與價格以 Google 官方公告為準。

---

### 步驟 2：開啟 API

左側選單「API 和服務」→「程式庫」。逐一搜尋，按「啟用」：

1. `Navigation SDK`（導航與地圖）
2. `Routes API`（算機車路線）
3. `Places API (New)`（搜尋地點）。注意要選有 **(New)** 的那個。

只有要編譯備案版 `fallback` 時，才加開第 4 個：`Maps SDK for Android`。

---

### 步驟 3：保護 Key

做三件事：**鎖 App、設預算警示、設每日上限**。

#### 3-1 查出套件名稱

套件名稱是 App 的「身分證字號」。公開版預設為 `com.motonav.app`，若你修改過專案，請以下方查到的值為準。  
用文字編輯器打開專案裡的 `app/build.gradle.kts`，找到這一行：

```text
applicationId = "這裡就是你的套件名稱"
```

引號裡的字就是你這份專案的實際套件名稱（預設是 `com.motonav.app`）。

#### 3-2 取得 SHA-1

SHA-1 是你這台電腦簽署 App 的「指紋」。  
**先做步驟 4，把 `sdk.dir` 填好**，再執行：

```powershell
# Windows PowerShell
.\gradlew.bat signingReport
```

```bash
# macOS / Linux（若顯示 Permission denied，先執行 chmod +x gradlew）
./gradlew signingReport
```

找到 `Variant: navsdkDebug`，複製底下 `SHA1:` 後面那串（長得像 `AA:BB:CC:...`）。  
編譯 `fallback` 版時，改看 `Variant: fallbackDebug`。

#### 3-3 限制金鑰

回到「API 和服務」→「憑證」→ 點你的金鑰：

1. 應用程式限制：選「Android 應用程式」→ 新增項目。
2. 套件名稱填專案的實際套件名稱（預設 `com.motonav.app`）。SHA-1 貼上剛剛那串。
3. API 限制：選「限制金鑰」，只勾步驟 2 啟用的 API。
4. 按「儲存」。幾分鐘後生效。

#### 3-4 設每月 US$1 預算警示

「帳單」→「預算和快訊」→「建立預算」。金額填 **US$1**。  
帳戶是台幣計價時，填約 NT$30。

> ⚠️ 預算警示**只會寄信通知，不會自動停止扣款**。所以下一項也要做。

#### 3-5 設每日呼叫上限

「IAM 與管理」→「配額與系統限制」。用 API 名稱篩選。  
把各 API 的每日請求上限改成建議值 **100**。  
某個 API 沒有「每日」項目時，把畫面描述給 AI，請它協助找可調整的配額。

---

### 步驟 4：填 `local.properties`

在專案根目錄（和 `gradlew.bat` 同一層）建立檔案 `local.properties`。  
可以複製 `local.properties.example` 再改名。檔案已存在就直接編輯。

**最精簡範本（Windows）：**

```properties
sdk.dir=C\:\\Users\\<你的使用者名稱>\\AppData\\Local\\Android\\Sdk
```

**macOS：**

```properties
sdk.dir=/Users/<你的使用者名稱>/Library/Android/sdk
```

**Linux：**

```properties
sdk.dir=/home/<你的使用者名稱>/Android/Sdk
```

注意：

- `<你的使用者名稱>` 要整個換掉，包含 `<` 和 `>`。
- 實際 SDK 路徑可在 Android Studio 的 SDK Manager 上方看到。

> 🔒 **`local.properties` 絕不上傳。** 不要放上 GitHub、不要傳給別人、不要貼給 AI。  

#### 選填：個人簽章（新手跳過）

換電腦也想直接覆蓋安裝時才需要。先建立一次金鑰檔，放在專案資料夾外並備份：

```powershell
# Windows PowerShell（keytool 找不到時，改用 & "$env:JAVA_HOME\bin\keytool.exe"）
mkdir C:\Users\<你的使用者名稱>\.motonav-keys
keytool -genkeypair -v -keystore C:\Users\<你的使用者名稱>\.motonav-keys\motonav-personal.jks -alias motonav -keyalg RSA -keysize 2048 -validity 10000
```

```properties
SIGNING_STORE_FILE=C\:\\Users\\<你的使用者名稱>\\.motonav-keys\\motonav-personal.jks
SIGNING_STORE_PASSWORD=
SIGNING_KEY_ALIAS=motonav
SIGNING_KEY_PASSWORD=
```

- 4 欄都要填，且金鑰檔存在才會生效。
- 簽章只套用在 **release** 版：`.\gradlew.bat :app:assembleNavsdkRelease`。產出在 `app\build\outputs\apk\navsdk\release\app-navsdk-release.apk`。
- 這把金鑰的 SHA-1 也要加進步驟 3-3。查法：`keytool -list -v -keystore <金鑰檔路徑>`。

---

### 步驟 5：編譯、安裝與測試 Android Auto

#### 5-1 手機開啟 USB 偵錯

1. 手機「設定」→「關於手機」→ 連點「版本號碼」7 次。
2. 回「設定」→「開發人員選項」→ 開啟「USB 偵錯」。
3. 接上電腦。手機跳出詢問時按「允許」。
4. 電腦執行 `adb devices`，看到一行裝置且顯示 `device` 就成功。

#### 5-2 編譯並安裝

```powershell
# Windows PowerShell
cd C:\Projects\MotoNav
.\gradlew.bat :app:assembleNavsdkDebug
adb install -r app\build\outputs\apk\navsdk\debug\app-navsdk-debug.apk
```

```bash
# macOS / Linux
cd ~/Projects/MotoNav
./gradlew :app:assembleNavsdkDebug
adb install -r app/build/outputs/apk/navsdk/debug/app-navsdk-debug.apk
```

第一次編譯要下載很多東西，請耐心等。看到 `Success` 就裝好了。

#### 5-3 測試 Android Auto

- 開發測試請使用 [Desktop Head Unit（DHU）](https://developer.android.com/training/cars/testing/dhu)。
- 實車測試可將自行簽章的版本發佈到 Google Play 內部測試，並透過 Google Play 安裝。
- 此 App 使用 Android for Cars App Library。Android Auto 的「不明來源」設定不適用於此類 App，直接安裝 APK 可能只在手機上可用。[Android 官方測試指南](https://developer.android.com/training/cars/testing)

#### 5-4 開好權限

第一次開啟 App，允許定位與通知。  
想鎖屏放口袋也持續測速：到「騎乘儀表」頁點電池提示卡，把電池用量設為「無限制」。

---

## 給 AI 讀的精確設定表

| 項目 | 精確值 / 指令 |
| --- | --- |
| 套件名稱 | `com.motonav.app`（實際值見 `app/build.gradle.kts` 的 `applicationId`） |
| 必開 API（預設 `navsdk` 版） | `Navigation SDK`、`Routes API`、`Places API (New)` |
| 加開 API（只有 `fallback` 版） | `Maps SDK for Android` |
| 金鑰應用程式限制 | Android 應用程式：`com.motonav.app` ＋ SHA-1 |
| SHA-1（Windows PowerShell） | `.\gradlew.bat signingReport` |
| SHA-1（macOS / Linux） | `./gradlew signingReport` |
| SHA-1 要看的區塊 | `Variant: navsdkDebug`（備案版：`Variant: fallbackDebug`） |
| 每月預算警示 | US$1（只通知，不停扣款） |
| 每日呼叫上限（建議） | 100 |
| 設定檔 | `local.properties`（專案根目錄，絕不上傳） |
| 基本欄位 | `sdk.dir`（必填） |
| 選填欄位：簽章 | `SIGNING_STORE_FILE`、`SIGNING_STORE_PASSWORD`、`SIGNING_KEY_ALIAS`、`SIGNING_KEY_PASSWORD` |
| 編譯（Windows PowerShell） | `.\gradlew.bat :app:assembleNavsdkDebug` |
| 編譯（macOS / Linux） | `./gradlew :app:assembleNavsdkDebug` |
| 備案版編譯（Windows PowerShell） | `.\gradlew.bat :app:assembleFallbackDebug` |
| 備案版編譯（macOS / Linux） | `./gradlew :app:assembleFallbackDebug` |
| APK 位置（預設版） | `app/build/outputs/apk/navsdk/debug/app-navsdk-debug.apk` |
| APK 位置（備案版） | `app/build/outputs/apk/fallback/debug/app-fallback-debug.apk` |
| 安裝（Windows PowerShell） | `adb install -r app\build\outputs\apk\navsdk\debug\app-navsdk-debug.apk` |
| 安裝（macOS / Linux） | `adb install -r app/build/outputs/apk/navsdk/debug/app-navsdk-debug.apk` |
| Android Auto | 開發測試用 DHU，實車從 Google Play 內部測試安裝 |
| 沒有 Key 可用的功能 | 離線騎乘儀表、測速模擬 |

---

## 常見問題

### 地圖全灰怎麼辦？

先到 App 設定頁驗證並儲存金鑰，再重新開啟 App。
再確認 Google Cloud 的套件名稱、SHA-1、已啟用的 API 和帳單都正確。

### Android Auto 找不到 App？

請依步驟 5-3 使用 DHU，或確認手機已透過 Google Play 安裝內部測試版本。

### 安裝失敗，顯示簽章不同（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`）？

手機上的舊版是用另一把金鑰簽的，例如換了電腦或從 debug 版改裝 release 版。  
先解除安裝舊版「誤入騎圖」再安裝（App 內的設定和常用地點會清掉）。
