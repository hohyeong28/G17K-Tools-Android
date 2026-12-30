# G17K Tools

G17K 스마트워치와 BLE로 연결해 펌웨어와 골프장 DB를 업데이트하고 워치 설정을 관리하는 Android 앱입니다.

## 개발 환경

- Kotlin 1.9.0, Android Studio, JDK 17
- Android SDK 35, 최소 지원 Android 6.0(API 23)
- Gradle 8.13, Android Gradle Plugin 8.13.2
- 앱 ID `com.mw.update4g17k`

## 주요 소스

Kotlin 소스는 [app/src/main/java/com/mw/update4g17k](app/src/main/java/com/mw/update4g17k)에 있습니다.

| 파일 | 역할 |
|---|---|
| `MainActivity.kt` | 메인 화면과 권한 요청을 관리합니다. 사용자가 기능을 선택하면 워치 연결 상태를 확인하고 작업 진행률과 결과를 표시합니다. |
| `WatchQrActivity.kt`, `WatchQr.kt` | 카메라로 읽은 QR 코드에서 MAC 주소를 추출합니다. BLE 검색 결과에서 주소가 일치하는 FITMADE-Y를 찾아 연결 대상으로 넘깁니다. |
| `UpdaterBleService.kt`, `BleReconnect.kt` | 백그라운드에서 BLE 연결을 유지하고 연결이 끊기면 저장된 기기에 재연결합니다. 워치의 AGPS 요청에 따라 스마트폰의 마지막 위치와 위성 보조 데이터를 전송합니다. |
| `WatchFiles.kt` | BLE SDK의 파일 송수신 요청과 응답을 연결합니다. 배터리 잔량과 버전을 조회하고 전송 진행률과 오류를 호출한 기능에 전달합니다. |
| `FirmwareVersion.kt`, `FirmwareOta.kt`, `OtaCheck.kt` | 펌웨어 파일명 끝의 세 자리 숫자를 워치 버전과 비교합니다. 새 버전이 있으면 UI 파일이 있는 경우 UI부터 전송하고, 펌웨어 설치 후 워치가 재연결되면 버전을 다시 확인합니다. |
| `BntReader.kt`, `DbCatalog.kt`, `DbTransfer.kt` | 워치의 `active.dat`와 스마트폰의 `latest.json`에서 릴리즈를 확인합니다. 카탈로그를 비교해 신규·변경 파일을 선별하고 전송 직전에 검증한 뒤 워치에 보냅니다. |
| `ClubDirectory.kt`, `ClubDialog.kt` | 골프장 ID 앞자리로 국가와 지역을 구분합니다. 국가·지역 필터와 골프장명 검색을 함께 적용하고 결과를 이름순으로 표시합니다. |
| `FaceEditor.kt`, `GolfFace.kt` | 사진을 확대·이동해 워치 화면에 맞게 자릅니다. 시간 위치와 색상, 날짜·요일, 걸음 수 표시 설정을 반영해 전송용 워치페이스를 만듭니다. |
| `FaceHistory.kt`, `FaceHistoryDialog.kt` | 전송에 성공한 워치페이스를 스마트폰에 저장합니다. 워치에 등록된 항목을 표시하고 저장한 디자인의 재전송과 삭제를 지원합니다. |
| `MusicTransfer.kt`, `WatchMusic.kt` | 선택한 MP3 파일을 워치로 전송합니다. 워치에 저장된 곡 목록을 조회하고 사용자가 선택한 곡을 삭제합니다. |
| `WatchNotificationListenerService.kt`, `WatchNotificationRelay.kt` | 스마트폰의 알림 등록과 해제 이벤트를 받아 사용자 설정에 따라 워치로 전달합니다. |
| `WatchSettingsUi.kt`, `WatchSettings.kt` | SOS 번호, 즐겨찾기 연락처, 세계시계 설정 화면을 제공합니다. 워치에 설정을 요청하고 응답을 받아 화면에 반영합니다. |
| `SosEditor.kt`, `SosContact.kt`, `SosCallerId.kt` | 긴급 연락처의 번호와 이름을 편집합니다. 워치에 저장된 이름과 스마트폰 주소록에서 찾은 이름을 구분해 표시합니다. |
| `SosWatchFont.kt`, `SosNameRequest.kt`, `SettingsBridge.kt` | 워치에서 표시할 수 있는 문자로 이름을 정리합니다. 이름 저장을 지원하는 워치에 BLE로 이름을 쓰거나 읽고 전송 결과와 응답을 확인합니다. |
| `FolderGrant.kt`, `ServerTree.kt` | 앱 시작 시 저장된 `Download/BnTDB` 읽기 권한을 확인합니다. 상위 폴더 권한을 한 번 허용하면 나중에 추가한 하위 폴더도 같은 권한으로 읽습니다. |
| `WeatherAccess.kt`, `WeatherLog.kt` | 날씨 인증키 파일과 위치 정보를 확인하고 워치로 보낸 날씨를 요약합니다. 앱 LOG에서 파일 읽기, 인증키 형식 검사, 기상청 조회와 워치 응답 결과를 확인할 수 있습니다. 인증키 원문은 표시하지 않습니다. |
| `WeatherDistricts.kt`, `WeatherRegion.kt` | [전국 시군구 행정경계 자료](app/src/main/assets/third_party/WeatherDistricts.txt)를 이용해 도시명을 표시하고, 스마트폰 좌표를 기상청 5km 격자로 변환합니다. |
| `WeatherMovement.kt` | BLE 연결 중 다른 앱이나 시스템이 제공한 위치로 격자 변경을 감지하고 30분마다 위치를 추가로 확인합니다. 첫 이동 후 자동 전송 간격은 최소 20분입니다. 워치의 직접 요청에는 이 제한을 적용하지 않습니다. |
| `WeatherSync.kt`, `KmaClient.kt`, `KmaForecast.kt` | 기상청에서 관측값과 예보를 조회해 워치에 표시할 날씨 정보로 변환합니다. 워치 요청이나 예약된 갱신 시점에 맞춰 동기화합니다. |

## 워치 연결과 데이터

스마트폰의 **내 파일 → 내장 저장공간 → Download**에 `BnTDB` 폴더를 만들고 그 안에 다음 세 폴더를 만듭니다.

```text
내장 저장공간
└── Download
    └── BnTDB
        ├── SERVER
        ├── FIRMWARE
        └── WEATHER
```

앱이 폴더 접근 권한을 요청하면 **`BnTDB`**를 선택하고 **이 폴더 사용**을 누릅니다. 한 번 허용하면 세 폴더를 모두 읽을 수 있습니다.

- `SERVER`에 골프장 DB와 `latest.json`을 둡니다.
- `FIRMWARE`에 펌웨어를 두고, UI 변경 시 UI 파일도 함께 둡니다. 워치 배터리가 50%를 초과해야 업데이트할 수 있습니다.
- `WEATHER`의 `weather.txt`에 기상청 인증키를 UTF-8로 저장합니다.
