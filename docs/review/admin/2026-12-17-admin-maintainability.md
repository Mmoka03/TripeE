# 관리자 백엔드 코드 재사용성 및 가독성 검토

2026-12-17 · `codex/feature-admin-improvements`

**관리자 백엔드의 재사용성 및 가독성 개선 6건을 완료하였다.** 도시 ID, 조건부 요청 헤더, 출처 판정, URL 검사 및 편집권 만료 계산을 공통화하였다. 사진 저장 단계와 통합 테스트를 분리하였다. 변경 과정에서 프로토콜이 생략된 URL 처리 결함을 발견하여 별도 회귀 테스트와 함께 수정하였다.

## 1. 적용 원칙

- 기존 [API 계약](../../backend/api-v1.md)과 [OpenAPI](../../backend/openapi-v1.json)를 유지한다. 응답 상태, 오류 코드, JSON Pointer, 오류 반환 순서, ETag, 트랜잭션 및 편집권 범위가 동일해야 한다.
- 한 클래스 내부에서 반복되는 조건은 먼저 이름이 명확한 private 메서드로 추출한다. 여러 클래스가 같은 이유로 변경되는 규칙에 한해 별도 타입을 검토한다.
- 범용 유틸리티 클래스나 공통 상위 컨트롤러에 서로 다른 업무 규칙을 모으지 않는다.

## 2. 항목별 구현 결과

| 순서 | 대상                     | 변경 전 문제                                               | 완료 기준                                              |
| ---- | ------------------------ | ---------------------------------------------------------- | ------------------------------------------------------ |
| C1   | 도시 ID 변환             | 6개 파일 9곳에 동일한 형식 검사와 오류 처리 존재           | 도시 경로 ID 규칙을 한 곳에서 관리                     |
| C2   | If-Match 검증            | 도시 노출 변경·삭제, 초안, 안전정보의 4곳에 헤더 검사 반복 | 공통 검사와 업무별 충돌 응답 분리                      |
| C3   | 초안 및 게시 검증        | 하나의 메서드에 배열별 검증과 중복 판정 혼재               | 상위 메서드에서 검증 순서와 업무 규칙을 확인할 수 있음 |
| C4   | 사진 업로드와 URL 검증   | 이미지 처리, 파일 저장 및 실패 복구가 한 메서드에 혼재     | 처리 순서와 복구 책임을 분리하고 URL 판정 공유         |
| C5   | 편집권 시간 및 표기 방식 | 시간 상수 분산, 중복 import와 긴 인라인 표현               | 정책을 한 곳에서 정의하고 관련 코드의 표기 통일        |
| C6   | 통합 테스트 구성         | 하나의 테스트 실패가 다른 시나리오 실행을 중단             | 실패 원인이 테스트 이름과 검증문에 드러남              |

### C1. 도시 경로 ID 변환

[AdminCityService](../../../backend/src/main/java/com/tripee/backend/service/admin/AdminCityService.java) 3곳, [PhotoController](../../../backend/src/main/java/com/tripee/backend/controller/admin/PhotoController.java) 2곳, [DraftController](../../../backend/src/main/java/com/tripee/backend/controller/admin/DraftController.java), [SafetyController](../../../backend/src/main/java/com/tripee/backend/controller/admin/SafetyController.java), [EditLockController](../../../backend/src/main/java/com/tripee/backend/controller/admin/EditLockController.java), [ExperienceSuggestionController](../../../backend/src/main/java/com/tripee/backend/controller/admin/ExperienceSuggestionController.java) 각 1곳에서 도시 ID 판정 코드를 별도로 관리하던 구조를 변경하였다.

- 도시 경로용 [CityId.parse(String)](../../../backend/src/main/java/com/tripee/backend/model/admin/CityId.java)에 양의 10진수 형식, 선행 0 금지, long 범위 및 400 `MALFORMED_REQUEST` 처리를 모은다.
- 도시 노출 변경과 삭제에서는 이미 변환한 ID를 내부 조회 메서드 `findById(long)`에 전달한다. 외부 요청을 처리하는 `find(String)`은 동일한 파서를 사용한다.
- 쿼리의 `INVALID_QUERY`, 본문의 422와 필드 경로, 0을 허용하는 편집 버전은 다른 규칙이다. 이들을 도시 경로 파서로 대체하지 않는다.
- **보존 검사** — 정상값, 0, 음수, 선행 0, long 최댓값과 범위 초과 입력을 매개변수화한다. 형식 오류와 존재하지 않는 정상 ID를 구분한다.

### C2. 조건부 요청 검사

[AdminCityService](../../../backend/src/main/java/com/tripee/backend/service/admin/AdminCityService.java)의 두 쓰기 경로, [DraftService.checkMatch](../../../backend/src/main/java/com/tripee/backend/service/admin/DraftService.java), [SafetyService.publish](../../../backend/src/main/java/com/tripee/backend/service/admin/SafetyService.java)에서 헤더 형식 검사를 공유한다.

[IfMatch.requireStrong(value)](../../../backend/src/main/java/com/tripee/backend/service/admin/IfMatch.java)는 헤더 누락 시 428, 형식 오류 시 400을 반환하고 유효한 값을 그대로 전달한다. 현재 버전과의 비교 및 불일치 메시지는 각 서비스에 유지한다. 도시 노출 변경과 삭제는 아래 검사를 같은 메서드에서 실행한다.

```java
String supplied = IfMatch.requireStrong(ifMatch);
if (!current.version().equals(supplied)) {
  throw new ApiException(HttpStatus.PRECONDITION_FAILED,
      "RESOURCE_VERSION_MISMATCH", "도시 상태가 변경되었습니다.");
}
```

**보존 검사** — 도시·초안의 412 `RESOURCE_VERSION_MISMATCH`와 안전정보의 412 `SAFETY_VERSION_MISMATCH`를 구분한다. 헤더 누락과 편집권 오류가 동시에 발생하는 요청도 검사한다. 공통 검사를 컨트롤러 진입 시점으로 이동하면 오류 우선순위가 달라질 수 있다.

### C3. 초안 검증과 게시 판정의 책임 분리

[DraftWriteValidator.validate](../../../backend/src/main/java/com/tripee/backend/service/admin/DraftWriteValidator.java)는 기본 정보, 태그, 사진, 콘텐츠, 안전정보를 순서대로 검증한다. 태그·사진·콘텐츠 반복문을 각각 `validateTags`, `validatePhotos`, `validateContentItems`로 분리한다. 중복 판정용 집합은 해당 배열의 검사 범위에 둔다. 안전 근거의 중복 판정은 전체 항목에 걸쳐 적용되므로 항목별 메서드에서 집합을 초기화하지 않는다.

[PublicationValidator](../../../backend/src/main/java/com/tripee/backend/service/admin/PublicationValidator.java)의 일반 콘텐츠와 안전정보는 확인 시각과 근거 메모가 모두 있는 출처가 하나 이상인지 같은 방법으로 판정한다. `hasVerifiedSource(item)`으로 조건만 공유하고 오류 경로와 메시지는 호출부에서 작성한다.

**보존 검사** — 미완성 초안 저장 허용과 게시 거절, 여러 출처 중 한 건만 확인된 경우, 배열의 두 번째 중복 항목 경로를 확인한다. 초안 입력의 첫 오류 반환과 게시 미리보기의 복수 위반 수집 방식을 각각 유지한다.

### C4. 사진 처리 단계와 URL 규칙 분리

[PhotoService.upload](../../../backend/src/main/java/com/tripee/backend/service/admin/PhotoService.java)는 메타데이터 검증, 편집권 확인, 디코딩, PNG 변환, 파일 저장, DB 등록 및 실패 시 정리를 수행한다. 이미지 형식·해상도 검증과 변환을 `normalizeImage(file)`로 추출한다. 등록 실패 시 정리는 `deleteAfterRegistrationFailure(path, failure)`로 분리한다. 이미지 처리 전과 DB 등록 직전에 편집권을 확인한다. 등록 실패 시 방금 저장한 파일을 삭제한다. 삭제까지 실패하면 최초 예외에 정리 예외를 첨부한다.

[사진 URL 검사](../../../backend/src/main/java/com/tripee/backend/service/admin/PhotoService.java)와 [출처 등록](../../../backend/src/main/java/com/tripee/backend/service/admin/SourceServiceImpl.java)은 URI 형식, 허용 스킴, 호스트, 길이 조건을 공유한다. [HttpUrl.isValid](../../../backend/src/main/java/com/tripee/backend/service/admin/HttpUrl.java)는 유효 여부만 반환한다. 사진의 첫 오류 반환과 출처 등록의 위반 목록 수집을 유지한다.

**보존 검사** — 잘못된 메타데이터, 파일 형식 불일치, DB 등록 실패 및 정리 실패를 검사한다. 정리 중 발생한 예외가 최초 등록 오류를 대체하지 않아야 한다.

### C5. 편집권 정책과 코드 표기 정리

[EditLockService](../../../backend/src/main/java/com/tripee/backend/service/admin/EditLockService.java)와 [EditLockRepository](../../../backend/src/main/java/com/tripee/backend/repository/admin/EditLockRepository.java)에서 [EditLeasePolicy](../../../backend/src/main/java/com/tripee/backend/model/admin/EditLeasePolicy.java)를 공유한다. 갱신 간격은 60초, 유효 기간은 300초이다. 서버 시각이 이전 갱신 시각보다 이른 경우에도 만료 시각을 앞당기지 않는다. [DB 제약](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L292)과 API의 값은 유지한다.

관련 파일을 수정할 때 동일 패키지의 와일드카드 import, 불필요한 전체 패키지명, 매개변수 들여쓰기를 함께 정리한다. 무관한 파일의 일괄 포맷 변경은 제외한다.

**보존 검사** — 만료 직전·정각, 갱신 후 응답과 DB 만료 시각 일치, 이전 세션의 반납 및 신규 소유자 보호를 확인한다.

### C6. 통합 테스트의 독립성 확보

[DraftWorkflowPostgresTest](../../../backend/src/test/java/com/tripee/backend/admin/DraftWorkflowPostgresTest.java)의 기존 단일 테스트를 17건으로 분리하고 URL 오류 경로 2건을 추가하였다. 정상 흐름에서는 도시 등록, 사진 업로드, 초안 저장, 게시, 감사 이력, 노출 변경, 초안 폐기, 도시 삭제와 사진 정리를 순서대로 확인한다. 이전 버전 거절, 안전정보 충돌과 롤백, 잘못된 사진, 추천 실패 등은 각 테스트가 필요한 데이터를 준비한다.

[AdminTestSessions](../../../backend/src/test/java/com/tripee/backend/admin/AdminTestSessions.java)는 위 테스트와 [AdminWriteGuardsPostgresTest](../../../backend/src/test/java/com/tripee/backend/admin/AdminWriteGuardsPostgresTest.java)가 공통으로 사용하는 관리자 세션과 CSRF 준비만 담당한다. [AdminHttpTestBase](../../../backend/src/test/java/com/tripee/backend/admin/AdminHttpTestBase.java)의 대역 기반 테스트와 [RepositoryFixtures](../../../backend/src/test/java/com/tripee/backend/admin/RepositoryFixtures.java)의 DB 준비 코드는 기존 역할을 유지한다.

## 3. 작업 및 검증 절차

1. 대상별 기존 정상·오류 응답을 확인하고 빠진 동작 보존 테스트를 먼저 추가한다. 현행 동작을 기록하는 테스트는 변경 전부터 통과하는 것이 정상이다. 별도의 결함이 발견되면 실패 재현과 수정 작업을 분리한다.
2. 한 번에 한 규칙만 추출하고 변경 전후 동일한 테스트를 실행한다. API 계약, DB 스키마와 업무 정책은 유지한다.
3. [전체 검사 절차](../../../tools/admin-review/README.md#자동-검사)로 일반 테스트, 격리 DB 테스트 및 응답 계약을 확인한다. 테스트 분리 후에는 전체 건수와 함께 필수 응답 조합이 유지되는지 확인한다.

## 4. 검증 결과 및 예외 처리 보완

- **수정 전 검사** — ID 경계값, 잘못된 버전 헤더, 확인된 출처가 한 건인 경우와 파일 정리 실패 시 예외 보존을 포함한 일반 테스트 376건이 통과하였다.
- **결함 재현** — 사진 및 출처에 `//example.org/a`를 전달한 회귀 테스트 2건이 추가로 실패하였다. 호스트가 존재해도 스킴은 null일 수 있다. 기존 허용 목록의 null 조회에서 `NullPointerException`이 발생하였다.
- **수정 결과** — 스킴을 문자열 상수와 비교하여 잘못된 입력을 422 `VALIDATION_FAILED`로 처리하였다. 사진에서는 `/metadata/sourceUrl`을 우선 반환하고 출처에서는 `/url`과 다른 필드의 위반을 함께 반환한다. 서비스와 MockMvc 양쪽에서 확인하였다.
- **최종 검수** — Mac에서 일반 테스트 378건과 Docker 격리 PostgreSQL 테스트 81건이 통과하였다. 실패·오류·건너뜀은 0건이며 `bootJar` 빌드가 성공하였다. OpenAPI 예시 150건과 MockMvc 응답 234건(경로·메서드·상태 53종)이 통과하였다. 필수 안전정보 충돌 3개 경로를 확인하였다.
- **범위** — 기존 API 계약과 PostgreSQL 스키마는 유지하였다. 프론트엔드, 성능 측정 및 04번 정책은 제외하였다.
