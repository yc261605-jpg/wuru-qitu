# 誤入騎圖

📖 **[使用說明書（安裝、申請 Google 金鑰、費用、常見問題）](docs/使用說明書.md)**

LibraRay 開發的 Android 機車導航與測速提醒 App，支援 Android Auto。

- 機車路線規劃與逐向導航
- 測速照相與區間測速提醒
- 騎乘儀表、騎乘紀錄與常用地點

下載：見 GitHub Releases（navsdk APK）。也可依下方說明自行編譯與客製化。

程式採 MIT 授權。騎乘時請保持注意力，遵守現場號誌與交通法規。

聯絡信箱：ruic7899@gmail.com

## 截圖

## 首次啟用

1. 在 Google Cloud 建立專案、綁定帳單。
2. 啟用 Routes API、Places API (New) 與 Navigation SDK。
3. 建立 API 金鑰，將應用程式限制設為 Android 應用程式。首次開啟 App 的設定頁會顯示套件名稱及目前 APK 的簽章 SHA-1，可一鍵複製。
4. 在 App 貼上金鑰並驗證。App 分別驗證 Places 和 Routes。儲存金鑰後重新開啟 App 確認 Navigation SDK，金鑰加密儲存在手機。Google Cloud 使用量與費用由你的帳戶負擔。

## 自行編譯

1. 安裝 JDK 17、Android SDK Platform 37.2（API 37，minor API 2）與 Android SDK Build-Tools 36.1.0（供 Windows 打包驗證使用）。將 `JAVA_HOME` 指向 JDK。
2. 將 [local.properties.example](local.properties.example) 複製為 `local.properties`，填寫本機 `sdk.dir`。公開導航版在 App 設定頁輸入自己的 Google API 金鑰。自訂備案變體若使用 Google 底圖，可在 `local.properties` 填 `PUBLIC_MAPS_DISPLAY_KEY=自己的金鑰`，並限制為 Maps SDK for Android、實際套件名稱與簽章。此欄位會打包進自訂備案 APK。
3. Windows 執行 `.\gradlew.bat :app:assembleNavsdkDebug`，macOS 或 Linux 執行 `./gradlew :app:assembleNavsdkDebug`。APK 位於 `app/build/outputs/apk/navsdk/debug/app-navsdk-debug.apk`。
4. 若要自簽 release，以 `keytool -genkeypair -keystore motonav-release.jks -alias motonav -keyalg RSA -keysize 2048 -validity 10000` 建立金鑰檔，移至專案外。在 `local.properties` 填寫 `SIGNING_STORE_FILE`（完整路徑）、`SIGNING_STORE_PASSWORD`、`SIGNING_KEY_ALIAS`、`SIGNING_KEY_PASSWORD`。使用 Gradle Wrapper 執行 `:app:assembleNavsdkRelease`，APK 位於 `app/build/outputs/apk/navsdk/release/`。請妥善保管本機設定與簽章金鑰。

macOS 的 `local.properties` 範例為 `sdk.dir=/Users/你的帳號/Library/Android/sdk`，Linux 則為 `sdk.dir=/home/你的帳號/Android/Sdk`。若 SDK 安裝在其他位置，請填入實際路徑。

### 客製化套件與名稱

- 在 `app/build.gradle.kts` 修改 `defaultConfig.applicationId`（預設 `com.motonav.app`）。安裝後以 App 設定頁顯示的套件名稱與簽章 SHA-1 更新 Google Cloud 金鑰限制。
- 在 `app/src/main/res/values/strings.xml` 修改 `app_name` 以自訂顯示名稱。散布自訂版本時請保留 MIT 授權全文與著作權聲明。

### Android Auto 測試

開發測試請使用 [Desktop Head Unit（DHU）](https://developer.android.com/training/cars/testing/dhu)。實車測試可透過 Google Play 內部測試安裝。Android Auto 的「不明來源」設定不適用於此 App 所用的 Android for Cars App Library。[Android 官方測試指南](https://developer.android.com/training/cars/testing)

## 維護者打包

在 Windows PowerShell 將 `ANDROID_HOME` 指向 Android SDK，並在 `local.properties` 設定自己的 release 簽章。`-VersionName` 是顯示版本，`-VersionCode` 是 Android 用來辨識升級順序的正整數。

```powershell
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\scripts\publish-public-apk.ps1 -VersionName 1.8.0 -VersionCode 16 -Build
```

省略 `-Build` 可先預演。APK 與 SHA-256 清單會寫入 `dist/v1.8.0/`。

## 使用條款與資料來源

誤入騎圖自有程式碼採 [MIT 授權](LICENSE)，歡迎自行編譯與客製化。另見 [App 使用條款](app/src/main/assets/legal/Terms.txt)與 [隱私政策](app/src/main/assets/legal/Privacy.txt)。警政署測速資料、Google Maps Platform 與第三方授權請見 [NOTICE](NOTICE) 與 App 的「資料來源與授權」。
