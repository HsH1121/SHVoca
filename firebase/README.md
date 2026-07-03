# Firestore 운영 가이드 (닉네임 게이트 / 기기 차단)

프로젝트: `shvoca` (Firebase 콘솔에서 이 프로젝트로 들어가서 작업)

관련 코드: `app/src/main/java/com/shvoca/app/data/FirestoreUserRepository.kt`,
`app/src/main/java/com/shvoca/app/ui/AppGate.kt`, 규칙 파일은 이 폴더의 `firestore.rules`.

## 1. 최초 설정 — config/app 문서

앱이 켜져 있는지, 정원이 몇 명인지는 `config` 컬렉션의 `app` 문서 하나로 관리한다.
**콘솔에서 수동으로 딱 한 번만 만들면 되고**, 클라이언트는 이 값을 절대 바꿀 수 없다
(등록될 때 `registeredCount`만 정확히 +1 하는 것만 허용됨. `firestore.rules` 참고).

Firestore Database → `config` 컬렉션 → 문서 ID `app`:

| 필드 | 타입 | 설명 |
|---|---|---|
| `enabled` | boolean | `false`면 전체 서비스 차단 (모두 "이용 불가" 화면) |
| `maxUsers` | number | 등록 허용 인원 수 |
| `registeredCount` | number | 현재까지 등록된 인원 수 (보통 `0`으로 시작) |

**필드 이름 철자를 꼭 정확히 맞출 것** — `maxUsers`(끝에 s), `registeredCount`. 오타가 나면
코드가 값을 못 찾아 기본값 `0`으로 처리되고, 그 결과 등록 시도마다 "정원이 가득 찼어요"가
바로 뜨는 버그가 난다 (실제로 한 번 겪었던 문제).

## 2. 등록된 사용자 확인 — nicknames 컬렉션

`nicknames` 컬렉션의 문서 하나 = 등록된 사용자 한 명. **문서 ID가 곧 닉네임**이다.

| 필드 | 설명 |
|---|---|
| `createdAt` | 등록 시각 (서버 타임스탬프) |
| `deviceId` | 등록한 기기의 식별자 (아래 4번 참고) |

`nicknames`는 `read: true`라 누구나 이 목록을 볼 수 있다. 그래서 검증(`verify`) 시에는
닉네임 존재 여부뿐 아니라 문서에 저장된 `deviceId`가 요청 기기의 것과 일치하는지도 같이
확인한다 (`FirestoreUserRepository.kt`). 이게 없으면 남의 닉네임을 알아내서 로컬 DB에
심어놓는 것만으로 그 사람 행세를 할 수 있었다.

컬렉션 상단에 표시되는 문서 개수가 `config/app`의 `registeredCount`와 일치하는지
가끔 확인하면 좋다.

## 3. 닉네임만 차단하고 싶을 때

`nicknames` 컬렉션에서 해당 닉네임 문서를 **삭제**하면 그 닉네임은 더 이상 유효하지
않은 것으로 처리된다 (다음 앱 실행 시 재등록 화면으로 튕겨나감).

⚠️ 이 방법은 완전한 차단이 아니다 — 같은 기기로 새 닉네임을 다시 등록하면 그냥 통과된다.
기기 자체를 막으려면 4번을 사용할 것. 그리고 삭제해도 `registeredCount`는 자동으로
줄지 않으니, 자리를 다시 열어주려면 `config/app`의 `registeredCount`를 콘솔에서 직접 -1 해야 한다.

## 4. 기기 단위 영구 차단/해제 — blockedDevices 컬렉션

닉네임을 바꿔가며 재등록해도 못 뚫도록, 기기 자체를 서버에서 차단할 수 있다.
`blockedDevices/{deviceId}` **문서가 존재하면 차단, 없으면 정상**이다. 클라이언트는
이 컬렉션에 쓰기가 아예 막혀 있어서 (`allow write: if false`), 오직 콘솔에서만
차단·해제가 가능하다.

### 차단할 기기의 deviceId 찾는 법

차단하려는 사용자의 `nicknames/{닉네임}` 문서를 열어서 `deviceId` 필드 값을 복사한다.

### 차단

`blockedDevices` 컬렉션에 문서 추가 → 문서 ID에 위에서 복사한 `deviceId` 값을 그대로
붙여넣기 → 필드는 없어도 됨 (문서 존재 자체가 차단 표시) → 저장.

해당 기기는 다음번 앱 실행(또는 재등록 시도)부터 "이용이 제한된 기기예요" 화면이 뜬다.

### 해제

`blockedDevices`에서 그 문서를 삭제하면 즉시 해제된다.

## 5. 앱 실행 로그 확인 — nicknames/{닉네임}/loginLogs 서브컬렉션

닉네임을 등록한 사용자가 앱을 켤 때마다(콜드 스타트) 그 사용자의 `nicknames/{닉네임}`
문서 아래 `loginLogs` 서브컬렉션에 문서가 하나씩 쌓인다. 콘솔에서 `nicknames` 컬렉션 →
해당 닉네임 문서를 열면 하위 컬렉션으로 바로 보인다.

| 필드 | 설명 |
|---|---|
| `deviceId` | 실행한 기기의 식별자 |
| `loggedAt` | 실제로 앱을 켠 시각. 오프라인 상태에서 실행했다면 기기에 큐로 남아있다가 이후 온라인이 됐을 때 그때 한꺼번에 올라오므로, 문서가 서버에 쓰인 시각과 다를 수 있다 |

`nicknames` 문서 자체는 `read: true`로 공개돼 있지만, 서브컬렉션은 부모와 별개로 규칙이
적용되므로 `loginLogs`는 따로 `allow read: if false`로 막아뒀다 — 그래서 로그인 이력이
공개 노출되지 않는다. 클라이언트는 문서를 추가만 할 수 있고, 확인은 Firebase 콘솔에서만
한다.

## 6. firestore.rules 배포

이 폴더의 `firestore.rules` 파일을 고쳤다면, 로컬 파일만으로는 반영되지 않는다.
Firebase 콘솔 → Firestore Database → **Rules** 탭 → 기존 내용을 전부 지우고
`firestore.rules` 파일 내용을 그대로 붙여넣기 → **게시(Publish)**.

(이 프로젝트에는 firebase CLI가 설치/로그인되어 있지 않아서 `firebase deploy`로 자동
배포는 못 하고, 콘솔에서 수동으로 붙여넣어야 한다.)
