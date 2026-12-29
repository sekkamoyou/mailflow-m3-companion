# MailFlow M3 Companion 0.5.0-alpha.4 릴리스 확인

이 문서는 [MailFlow M3 Companion](https://github.com/sekkamoyou/mailflow-m3-companion) 저장소에서 알파 APK를 빌드하고 검증하는 방법을 다룬다. 명령은 `mailflow-m3-companion` 디렉터리에서 실행한다. 아래 빌드 및 서명 명령은 원격에 게시하지 않는다. 서명 키와 비밀번호는 저장소·빌드 산출물·로그에 남기지 않는다.

## 지원 버전과 빌드 식별자

- 설치 후 앱 이름은 **MailFlow M3**다.
- `applicationId = "dev.mailflow.m3"`, `versionCode = 10`, `versionName = "0.5.0-alpha.4"`.
- 최소 지원 버전은 Android 8.0(API 26)이다. `targetSdk = 37`이고 `compileSdk`는 API 37.1이다. Java 소스와 대상 호환성은 17이며 빌드는 JDK 21, Android SDK Platform 37.1, SDK Build Tools, Platform Tools를 기준으로 한다.
- 선택 환경 변수 `BUILD_SHA`는 비어 있거나 7~64자리 16진수만 허용한다. 잘못된 값은 Gradle 구성 단계에서 즉시 실패한다. 값은 `BuildConfig.BUILD_SHA`로 노출하며 앱 정보에서 앞 7자리만 표시한다.
- Gradle Wrapper는 `gradle-9.5.0-bin.zip`이며 `gradle/wrapper/gradle-wrapper.properties`에 `distributionSha256Sum=553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746`을 고정했다. 이 값은 https://gradle.org/release-checksums/ 와 https://services.gradle.org/distributions/gradle-9.5.0-bin.zip.sha256 두 출처에서 동일하게 확인한 bin ZIP SHA-256이다. 로컬 `gradle/wrapper/gradle-wrapper.jar` SHA-256도 공식값 `497c8c2a7e5031f6aa847f88104aa80a93532ec32ee17bdb8d1d2f67a194a9c7`과 일치함을 확인했다. 추측한 해시로 바꾸지 않는다.

## 푸시 검증

- 새 설치에서 자동 모드, 기존 직접 연결 사용자의 설정 유지, 푸시 전용 오류와 재시도, 기기 알림 권한 거부를 확인한다.
- Google Play 서비스가 있는 기기에서 푸시 테스트, 앱 프로세스 종료 후 화면 꺼짐 수신, 읽음 동기화와 중복 제거를 검사한다. 시스템 설정의 강제 종료는 사용자가 앱을 다시 열기 전까지 수신을 제한한다.
- 앱 잠금·로그아웃·서버 전환 후 이전 알림이 표시되지 않는지 검사한다. 실제 기기에서 외부 배포자와 직접 연결도 확인한다.

## 서버 호환성

실제 서버 검증 전에 [컴패니언 서버 안내](server/README.md)에 따라 메인 프로젝트의 `dev/companion` 브랜치에서 백엔드 4.8.1과 `frontend-material` 0.10.0을 함께 빌드한다. 기존 MailFlow 서버와 데이터베이스를 그대로 사용한다. 0.5.0-alpha.4 앱의 브라우저 PKCE 로그인은 `/api/auth/android`, `/api/auth/android/authorize`, `/api/auth/android/exchange`와 `#android-signin` 처리에 의존한다. 계정 연결과 재인증은 `/oauth/android/google` 및 `/oauth/android/microsoft`의 소유자 확인을 사용한다. 브라우저 세션과 앱 세션이 분리된 환경의 OAuth 결과는 `/oauth/android/result/start`와 `/oauth/android/result/consume`을 사용하며, 이 엔드포인트가 없는 구버전 서버에서는 앱이 기존 URL과 계정 목록 확인으로 폴백한다. 실시간 알림과 놓친 알림 복구는 `/ws`의 `android_alerts` 재개 프레임과 알림 아바타 경로를 사용한다. 앱 정보는 `/api/version`에서 서버 버전과 빌드를 표시한다.

기존 VAPID 키를 유지하고 `0088_android_push_subscriptions.sql` 마이그레이션을 적용한다. 앱 서명 키는 서버에 올리지 않는다. 기존 서버에 VAPID만 있으면 웹 형식의 암호화된 알림을 받는다. 기기별 푸시 테스트와 세션별 구독, ID만 전달하는 메일 알림에는 이번 서버 변경이 필요하다. OAuth 결과 참조는 서버 메모리에만 10분 동안 최대 1000건 보관되므로 서버가 재시작되면 진행 중인 결과는 사라진다. Docker Compose를 사용하면 백엔드와 `frontend-material` 이미지를 함께 다시 빌드한다.

Android 17에서는 일반 도메인도 사설 IP로 해석되면 연결 전에 근처 기기 권한을 요청한다. 사내 Wi-Fi에서 서버 주소 확인과 브라우저 로그인을 각각 시도하고, 거부한 뒤 시스템 설정에서 권한을 허용해 재시도한다. 공인 주소만 반환하는 도메인과 Android 16 이하에서는 이 권한을 요청하지 않는지 확인한다.

## 서명 없이 빌드(기본, unsigned)

키 관련 환경 변수를 하나도 설정하지 않으면 release 서명 설정을 만들지 않는다. 디버그 키로 대체 서명하지 않는다.

```sh
BUILD_SHA="$(git rev-parse HEAD)" ./gradlew clean testDebugUnitTest lintDebug lintRelease assembleRelease bundleRelease
```

- APK 산출물은 `app/build/outputs/apk/release/app-release-unsigned.apk`이며 배포와 설치 전에 별도 서명이 필요하다.
- AAB 산출물은 `app/build/outputs/bundle/release/app-release.aab`이며 업로드 전에 Play App Signing 또는 업로드 키 서명이 필요하다.
- `app/build/outputs/apk/debug/app-debug.apk`는 개발용이며 배포하지 않는다.

## GitHub 알파용 APK 서명

저장소 루트에서 실행한다. 위의 서명 없는 빌드가 끝나면 Android SDK Build Tools의 `apksigner`로 APK에 직접 서명할 수 있다. `MAILFLOW_RELEASE_STORE_FILE`과 `MAILFLOW_RELEASE_KEY_ALIAS`에는 배포용 키 파일과 별칭을 지정한다. 비밀번호는 서명 도구의 프롬프트에서 입력한다.

```sh
mkdir -p dist/0.5.0-alpha.4
apk=dist/0.5.0-alpha.4/MailFlow-M3-0.5.0-alpha.4.apk
apksigner sign --ks "$MAILFLOW_RELEASE_STORE_FILE" \
  --ks-key-alias "$MAILFLOW_RELEASE_KEY_ALIAS" --v4-signing-enabled false \
  --out "$apk" app/build/outputs/apk/release/app-release-unsigned.apk
apksigner verify --verbose --print-certs "$apk"
zipalign -c -P 16 4 "$apk"
git archive --prefix=mailflow-m3-companion-0.5.0-alpha.4/ \
  -o dist/0.5.0-alpha.4/MailFlow-M3-0.5.0-alpha.4-source.zip HEAD
(cd dist/0.5.0-alpha.4 && shasum -a 256 MailFlow-M3-0.5.0-alpha.4.apk MailFlow-M3-0.5.0-alpha.4-source.zip > SHA256SUMS)
```

인증서 SHA-256은 [README](README.md)의 배포 인증서 지문과 비교한다. `SHA256SUMS`에는 APK와 소스 ZIP의 해시를 담는다. 후속 업데이트는 같은 서명 키와 패키지 이름을 유지하고 `versionCode`를 올린다.

공개가 승인되면 `sekkamoyou/mailflow-m3-companion`의 검토된 커밋에 `v0.5.0-alpha.4` 사전 릴리스를 만들고 서명한 APK, 소스 ZIP, `SHA256SUMS`를 첨부한다. Obtainium에서 같은 저장소의 사전 릴리스가 감지되는지 확인한다. 빌드 로그, 매핑 파일, 로컬 설정, 서명 키는 첨부하지 않는다.

## Gradle에서 직접 서명하는 방법

아래 네 환경 변수를 모두 설정해야 서명한다. 일부만 설정하면 누락된 변수 이름과 함께 즉시 실패한다. 키 파일은 저장소 밖에 두고 CI 비밀 저장소나 권한이 제한된 환경에서만 주입한다. keystore 경로는 읽을 수 있는 파일이어야 한다.

| 환경 변수 | 값 |
| --- | --- |
| `MAILFLOW_RELEASE_STORE_FILE` | 읽을 수 있는 개인 keystore 파일의 절대 경로 |
| `MAILFLOW_RELEASE_STORE_PASSWORD` | keystore 비밀번호 |
| `MAILFLOW_RELEASE_KEY_ALIAS` | 서명 키 별칭 |
| `MAILFLOW_RELEASE_KEY_PASSWORD` | 키 비밀번호 |

```sh
BUILD_SHA="$(git rev-parse HEAD)" \
./gradlew clean testDebugUnitTest lintDebug lintRelease assembleRelease bundleRelease
```

- 서명된 산출물은 `app-release.apk`와 `app-release.aab`이다.
- 서명 확인은 `apksigner verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk`로 서명자 인증서가 개인 키인지 확인하고 디버그 인증서(`CN=Android Debug`)가 아닌지 확인한다. AAB는 `jarsigner -verify -verbose -certs app/build/outputs/bundle/release/app-release.aab` 또는 Play Console 업로드로 확인한다.
- release는 R8 코드 축소와 리소스 축소를 사용하며 `app/proguard-rules.pro`를 적용한다. 릴리스 빌드로 로그인, 메일 열기, 작성, 예약 메일, 알림, OAuth 계정 연결과 결과 확인, 첨부 미리보기를 한 번 이상 스모크 테스트한다.

## 산출물 점검

1. **버전과 서명** `apkanalyzer manifest version-code/version-name` 또는 `aapt2 dump badging`으로 `10`과 `0.5.0-alpha.4`를 확인한다. 위 `apksigner`와 `jarsigner`로 서명 상태를 확인한다. unsigned 산출물은 서명 검증이 실패하는 것이 정상이다.
2. **16KB 네이티브 라이브러리** Android 15 이상 16KB 페이지 기기 지원을 위해 APK와 AAB 안 `.so`를 확인한다.
   - `unzip -l app-release.apk | grep '\.so$'`로 현재 의존성의 `libandroidx.graphics.path.so` 포함 여부를 확인한다.
   - `zipalign -c -P 16 -v 4 app-release.apk`로 16KB 정렬을 확인한다.
   - 각 `.so`를 꺼내 `llvm-readelf -lW <lib.so> | grep LOAD`에서 `Align 0x4000`(16KB)을 확인한다.
   - AAB는 `bundletool build-apks`로 생성한 APK 세트에도 같은 `zipalign -c -P 16` 검사를 적용한다.
3. **권한과 개인정보** 매니페스트 권한은 `INTERNET`, `ACCESS_NETWORK_STATE`, `WAKE_LOCK`, `ACCESS_LOCAL_NETWORK`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`뿐인지 확인한다. `allowBackup=false`, 데이터 추출 규칙의 sharedpref 제외, release의 `cleartextTrafficPermitted="false"` 기본 설정, 디버그 전용 cleartext 예외(localhost, 127.0.0.1, 10.0.2.2)가 release에 남지 않는지 확인한다. 서버 주소·계정·알림 옵트인은 사용자가 입력하며 분석·광고·크래시 수집 SDK를 추가하지 않는다. 세션과 기기 신뢰 쿠키는 Android Keystore로 암호화되고 AI 작업 기록은 서버와 사용자에 묶인 별도 Keystore 암호화 슬롯에 저장된다. 로컬 충돌 보고서는 예외 클래스·메서드 이름, 파일·줄 번호, 앱 버전, Android SDK만 허용 목록으로 저장하며 예외 메시지, 스레드 이름, 메일 내용은 기록하지 않는다. 개인정보 처리방침과 Data safety에는 Google Play 서비스 또는 선택한 UnifiedPush 제공자를 통한 암호화 알림 전달, 자체 서버 직접 연결, 알림 미리보기 기본 꺼짐, 사용자 지정 알림음의 기기 로컬 저장, AI 사용 시 선택한 메일 내용이 서버 AI 제공자에게 전달되는 점, 암호화된 AI 기록의 사용자 삭제 방식, 진단 보고서의 개인정보 제거를 사실대로 적는다.
4. **포그라운드 서비스 의무** `NotificationService`는 사용자가 선택한 직접 연결이나 자동 모드의 푸시 등록 실패 시에만 시작하고 지속 알림과 중지 동작을 제공한다. `specialUse` FGS 타입과 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 설명을 유지하고 Play Console 정책상 특수 용도 선언·심사·개인정보 고지를 준비한다. 부팅 시 자동 시작 리시버와 백그라운드 임의 시작은 없으며 사용자가 앱을 강제 종료하면 Android가 서비스와 알림을 막는다. 다음 앱 실행 전까지 알림이나 복구가 동작하지 않는다는 점을 설명한다. 알림 권한 없이 숨은 실행을 추가하지 않는다. 잠금과 로그아웃 시 서비스와 알림을 정리한다.
5. **격리 PDF 서비스** `AttachmentPdfService`는 `exported="false"`와 `isolatedProcess="true"`를 유지한다. PDF는 읽기 전용 파일 디스크립터와 단방향 파이프로만 전달하고 원본 PDF를 메인 프로세스나 인쇄 제공자에게 넘기지 않는다. Android 15 이상의 비밀번호 입력과 텍스트 추출은 API 35 클래스에만 두어 Android 8~14 격리 프로세스가 해당 클래스를 로드하지 않게 한다.
6. **라이선스** 앱 저장소의 [AGPL-3.0 라이선스](LICENSE)를 확인하고 배포 APK에 해당하는 소스와 앱 정보의 저장소 링크를 함께 제공한다. 의존성 라이선스 고지를 누락하지 않는다.

## 게시 전 체크리스트

- [ ] `BUILD_SHA`가 실제 배포 커밋과 일치하거나 비어 있음
- [ ] 서버와 `frontend-material`이 같은 리비전이며 필요한 Android 인증·OAuth 결과·알림 경로를 제공함
- [ ] 배포용 APK에 서명했고 인증서 지문을 대조함
- [ ] 단위 테스트·lint·release 빌드 통과
- [ ] APK/AAB 16KB 정렬·네이티브 라이브러리 확인
- [ ] 매니페스트 권한·release cleartext 금지·격리 PDF 서비스 확인
- [ ] 개인정보 처리방침·Data safety·FGS 선언 갱신
- [ ] AGPL-3.0 고지와 소스 제공 경로 확인
- [ ] release 빌드에서 로그인·메일·작성·알림·OAuth 결과·첨부 미리보기 스모크 테스트 완료
- [ ] keystore·비밀번호·로컬 SDK 경로·임시 테스트 산출물이 커밋에 없음
