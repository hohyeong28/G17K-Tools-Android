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
| `MainActivity.kt` | 메인 화면, 권한 요청, 기능별 실행 및 진행 상태 표시 |
| `UpdaterBleService.kt`, `BleReconnect.kt` | BLE 연결과 자동 재연결, AGPS 요청 처리 |
| `WatchQrActivity.kt`, `WatchQr.kt` | QR 코드에서 MAC 주소를 읽고 일치하는 FITMADE-Y 검색 |
| `WatchFiles.kt` | BLE 파일 전송과 워치 응답 처리 |
| `FirmwareOta.kt`, `OtaCheck.kt` | UI와 펌웨어 순차 전송, 재부팅 후 설치 버전 확인 |
| `BntReader.kt`, `DbCatalog.kt`, `DbTransfer.kt` | 릴리즈 비교, 변경된 골프장 DB 선별 및 전송 |
| `ClubDirectory.kt`, `ClubDialog.kt` | 국가·지역·골프장명 검색 |
| `FaceEditor.kt`, `GolfFace.kt`, `FaceHistory.kt` | 사진 편집, 워치페이스 생성, 저장 및 재전송 |
| `MusicTransfer.kt`, `WatchMusic.kt` | MP3 전송과 워치 음악 관리 |
| `WatchNotificationRelay.kt`, `WatchSettingsUi.kt` | 알림 전달, SOS·연락처·세계시계 설정 |
| `WeatherSync.kt`, `KmaClient.kt` | 날씨 조회 및 워치 동기화 |

## 빌드 준비

1. Android Studio에서 저장소 루트를 엽니다.
2. 아래 라이브러리를 별도로 준비해 `app/libs/`에 넣습니다. **저장소에는 외부 SDK 바이너리가 포함되어 있지 않습니다.**
3. Gradle 동기화 후 Windows에서 `.\gradlew.bat :app:assembleDebug`를 실행합니다.

| 구분 | 필요한 파일 |
|---|---|
| BLE·DFU | `AndroidBaseBle.aar`, `AndroidSmaBle.aar`, `AndroidDfuLib.aar` |
| 이미지 변환·SiFli | `BmpConvert_V1.6.0_10604-release.aar`, `ezip-release_2.4.1.aar`, `SifliDFU-release.1.1.24_bindact.aar` |
| QR 인식 | `core-3.5.3.jar`, `zxing-android-embedded-4.3.0.aar` |

## 워치 연결과 데이터

- BLE SCAN 또는 QR로 워치를 연결합니다.
- 스마트폰의 `Download/BnTDB/SERVER/`에 골프장 DB와 `latest.json`을 둡니다.
- `Download/BnTDB/FIRMWARE/`에 펌웨어를 두고, UI 변경 시 UI 파일을 함께 둡니다. 워치 배터리가 50%를 초과해야 업데이트할 수 있습니다.
- 날씨 기능은 `Download/BnTDB/WEATHER/weather.txt`에서 사용자 인증키를 읽습니다.
- 공개 소스에는 AGNSS 소켓 인증값이 없습니다. 앱 내부 저장소의 `files/agnss.properties`에서 `user`와 `pwd`를 읽습니다. 설정이 없으면 SDK가 제공하는 다운로드 URL을 사용하며 URL도 없으면 해당 요청은 실패합니다. 기존 소켓 통신은 평문이므로 운영 환경에서는 전송 보안을 먼저 검토하세요.
