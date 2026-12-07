# 誤入騎圖 v1.6.0 發布前審查

公開版發行導航版（navsdk）APK。

## Google Maps Platform

- 一般條款 §3.2.2、§3.2.3、§4.4 涵蓋使用者條款、顯名、儲存與定位隱私。非 EEA 帳務的產品專屬條款 A.3、B.13、B.15、B.20 分別說明識別碼、Navigation SDK、Places 與 Routes。帳務地區、實際合約版本、可用方案、資格與另行約定尚未核對。本報告未把一般文件當成專案特別許可。
- 專屬條款提及有限座標留存。本版採更短留存範圍，只為當次畫面／行程持有 Google 地點內容或完整路線。資料庫只保留 placeId、使用時間、位置分類、排序與本機或使用者提供的名稱。舊版 placeId 列未記錄名稱來源，遷移保留固定的家／公司與 placeId，其他名稱換成通用標籤。無 placeId 的手填資料維持原樣。
- Navigation SDK for Android 官方政策限制商業應用，另有原生條款、駕駛提示與安全 UI 要求。現有程式在開始導航流程顯示 SDK 原生對話框。對外上架前須核對「初次使用」時機、商業應用資格、專案合約、機車地區支援與自訂車機呈現。
- Google 的 Android Auto 指南目前把 Navigation SDK 投影整合列為 Preview，並要求上架審核。這不能推定現有兩個變體（尤其 fallback 的 Maps SDK 與 Routes 機車逐向導航投影）已獲准。一般條款對車內嵌入式系統有限制。專案須確認實際 Android Auto 投影、車機內嵌與 Google 合約適用範圍，並驗證兩個變體在車機顯名不被遮擋。當前不做對外申請或聯絡。
- 發布前應提供公開可讀的使用條款與隱私政策，核對營運身份、聯絡方式、資料收集與留存、事前定位告知或同意、SDK 聲明，以及適用法域。APK 內是供審查的本機草稿。

官方資料：
- https://cloud.google.com/maps-platform/terms
- https://cloud.google.com/maps-platform/terms/maps-service-terms
- https://cloud.google.com/terms/maps-platform/eea
- https://developers.google.com/maps/documentation/places/web-service/policies
- https://developers.google.com/maps/documentation/routes/policies
- https://developers.google.com/maps/documentation/navigation/android-sdk/policies
- https://developers.google.com/maps/documentation/navigation/android-sdk/android-auto

## 政府資料與開源元件

- APK 內的「資料來源與授權」列出警政署 7320 及 13940，包含提供機關、資料集、資料版本、官方連結與政府資料開放授權。Google 與其他第三方元件各適用自身條款，誤入騎圖 公開版自有程式碼採 MIT。
- APK 內有逐變體解析的相依清單、SDK 原始授權通知、Cronet 版本授權、PSL 與 GPLv2 Classpath Exception 等文件。個別上游原始 notice 保留著作權人聯絡資料，公開匯出只對已固定檔案雜湊的通知放行其上游聯絡資料，其他個資規則仍套用。
- OkHttp APK PSL 資產已比對固定上游版本，應確保持續可取得對應 MPL 原始資料。Desugar 已定位到 2.1.5 發版來源樹及授權。公開分發前須驗證完整對應源碼、變換工具／設定與提供方式，並確認各 SDK 內第三方通知及其部分源碼提供義務。清單列的是有解析的輸入模組，包含未產生 APK 程式碼的註記及建置用工件。

- 11 處區間測速的 App 參考值、官方距離、方向及查核日期見 [App 資料來源](../app/src/main/assets/legal/Data-sources.txt)。萬壽路、青山路與中仁隧道的內建值與警方表列值有差異。中仁隧道官方表列雙向各兩段，App 採單一參考值。
- Google Encoded Polyline 格式、測試範例及第三方固定版本來源見 [第三方來源](../app/src/main/assets/legal/Source-access.txt)。

## 圖像權源

已確認（2026-12-05，專案擁有者確認）：三張母圖及其衍生資產均為專案擁有者本人生成。著作人：LibraRay（專案擁有者本人創作）。修改、APK 散布與公開儲存庫再散布的權利已確認。

依 2026-12-04 的視覺決定，App 與公開匯出沿用既有三張母圖的衍生資產。紫碳與紅鈦車標位於 core/nav-api/src/main/res/drawable-nodpi。啟動圖示位於 app/src/main/res 下的 drawable-nodpi 與各 mipmap 尺寸。
