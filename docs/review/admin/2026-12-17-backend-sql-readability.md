# 백엔드 및 PostgreSQL 가독성 개선 결과

2026-12-17 · `codex/feature-admin-improvements` · [기존 C1~C6 결과](2026-12-17-admin-maintainability.md)

**백엔드 6건과 SQL 4건을 모두 구현하고 검증하였다.** 아래 순서로 진행하였다. 기존 API 응답과 커서 형식, DB 제약, 앱 계정 권한을 유지하였다. 표의 순서는 코드 오독과 중복 수정 위험을 기준으로 정하였다.

| 순서 | 우선순위 | 대상            | 완료 작업                                      |
| ---- | -------- | --------------- | ---------------------------------------------- |
| 1    | P1       | S1 프로비저닝   | 실제 권한과 다른 설명 정정                     |
| 2    | P1       | C7 초안 이력    | 동일한 변경 이력 기록 2곳 통합                 |
| 3    | P1       | C8 도시 생성    | 결과 배열을 이름 있는 반환 타입으로 교체       |
| 4    | P2       | S2 스키마 구성  | 초기화 순서와 제약의 적용 시점 설명            |
| 5    | P2       | S3 복합 조건    | 상태별 CHECK 및 트리거 분기 재배치 없이 줄바꿈 |
| 6    | P2       | C9 목록 조회    | 커서 변환 공통화 및 조회 개수의 책임 명시      |
| 7    | P2       | C10 초안 생성   | 복사 단계를 메서드로 분리                      |
| 8    | P2       | C11 경험 추천   | 편집권 확인과 외부 호출 경계 표시              |
| 9    | P3       | S4 상세 조회    | 안전정보 조회 SQL의 구조와 표기 통일           |
| 10   | P3       | C12 패키지 참조 | 동일 패키지 import와 불필요한 전체 경로 정리   |

## 1. 백엔드

### C7. 초안 저장과 안전정보 재검토의 감사 이력

일반 초안 저장과 안전정보 재검토에 반복되던 변경 후 조회 및 이력 저장 코드를 [DraftRepository.recordDraftUpdate](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftRepository.java#L175)로 추출하였다. 두 경로 모두 버전 증가 직후 같은 트랜잭션에서 호출한다. 입력 오류 경로 `/safetyDraft`와 `/safety`는 구분한다. [게시 스냅샷](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftPublicationStore.java#L49)은 국가·태그·확정 안전정보를 담는 버전 2 구조를 유지한다.

[저장소 테스트](../../../backend/src/test/java/com/tripee/backend/admin/DraftRepositoryPostgresTest.java)에서 서로 다른 관리자가 저장·재검토를 수행한 뒤 두 건의 `UPDATE_DRAFT` 이력에서 작업자, 버전 ID, 변경 전후 JSON을 모두 대조하였다.

### C8. 도시와 초안의 생성 결과

[AdminCityRepository](../../../backend/src/main/java/com/tripee/backend/repository/admin/AdminCityRepository.java#L8)의 반환 타입을 다음과 같이 변경하였다.

```java
record CreatedCityIds(long cityId, long draftRevisionId) {}
```

[JdbcAdminCityCommands](../../../backend/src/main/java/com/tripee/backend/repository/admin/jdbc/JdbcAdminCityCommands.java#L59)와 [Querydsl 구현](../../../backend/src/main/java/com/tripee/backend/repository/admin/querydsl/QuerydslAdminCityRepository.java#L40)이 같은 타입을 반환한다. [AdminCityService](../../../backend/src/main/java/com/tripee/backend/service/admin/AdminCityService.java#L99)는 `created.cityId()`와 `created.draftRevisionId()`를 읽고 기존 HTTP 응답을 구성한다. 테스트의 위치 기반 배열 접근도 교체하였다. 서비스 테스트에서는 서로 다른 ID를 사용하고 격리 DB에서는 도시의 초안 참조와 초안의 소속 도시를 대조하였다.

### C9. 관리자 목록 커서

세 목록이 URL용 Base64와 JSON으로 커서를 변환한다. 조회 조건과 추가 1건을 요청하는 위치는 서로 다르다.

| 목록                                                                                               | 커서에 함께 저장하는 값 | 현재 추가 1건을 요청하는 위치                                                                                                       |
| -------------------------------------------------------------------------------------------------- | ----------------------- | ----------------------------------------------------------------------------------------------------------------------------------- |
| [도시](../../../backend/src/main/java/com/tripee/backend/service/admin/AdminCityService.java#L117) | 검색어, 노출 상태       | [Querydsl 저장소](../../../backend/src/main/java/com/tripee/backend/repository/admin/querydsl/QuerydslAdminCityRepository.java#L46) |
| [출처](../../../backend/src/main/java/com/tripee/backend/service/admin/SourceServiceImpl.java#L55) | 검색어                  | 서비스                                                                                                                              |
| [감사](../../../backend/src/main/java/com/tripee/backend/service/admin/AuditService.java#L34)      | 도시 참조 ID            | 서비스                                                                                                                              |

[CursorCodec](../../../backend/src/main/java/com/tripee/backend/service/admin/CursorCodec.java)에서 변환을 담당한다. 각 서비스는 커서 필드명, 필터 일치 검사, 양수 경계값과 오류 응답을 유지한다. 도시 저장소는 `pageSize`, 출처·감사 저장소는 `fetchLimit`을 받으며 추가 1건의 계산 위치는 유지하였다. 기존 커서 문자열과의 일치, 변경된 필터 거절 및 마지막 페이지 처리를 확인하였다.

### C10. 게시본에서 수정 초안을 만드는 순서

[DraftRepository.create](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftRepository.java#L42)에서 도시 참조 조회, 새 버전 할당, 태그·사진 복사, 콘텐츠·출처 복사, 도시 참조 갱신, 이력 기록의 순서를 확인할 수 있다. SQL 매개변수와 지역 변수에서 버전 ID와 콘텐츠 ID를 구분하였다. 폐기된 버전 번호의 재사용 방지를 위해 감사 이력까지 확인하는 이유를 SQL 바로 앞에 기록하였다.

테스트에서 출처 검토 기록과 태그 복사, 폐기 후 새 버전 번호 부여를 확인하였다. 별도 테스트에서는 복사 후 트랜잭션을 롤백하여 기존 도시 참조와 감사 이력이 유지되고 추가 버전이 남지 않는지 확인하였다. 보류 중인 04번 정책은 유지하였다.

### C11. 경험 추천 요청

[ExperienceSuggestionService.suggest](../../../backend/src/main/java/com/tripee/backend/service/admin/ExperienceSuggestionService.java#L48)는 입력 검증 후 편집권 검사 트랜잭션 안에서 `verifyDraftAndSources`를 호출한다. 해당 트랜잭션이 끝난 후 `requestSuggestions`로 외부 요청을 실행하고 응답을 검증한다. [API 계약](../../backend/api-v1.md#L235)과 [서비스 테스트](../../../backend/src/test/java/com/tripee/backend/admin/ExperienceSuggestionServiceTest.java)를 대조하고 호출 시점, 자동 저장 금지, 502·504 처리, 요청 중단 시 외부 작업 취소 및 호출 스레드의 인터럽트 상태 복원을 확인하였다.

### C12. 불필요한 패키지 참조

변경 전 메인 Java 파일 100개 중 14개가 자기 패키지를 와일드카드로 가져왔다. [AdminCityController](../../../backend/src/main/java/com/tripee/backend/controller/admin/AdminCityController.java)와 [CitySearch](../../../backend/src/main/java/com/tripee/backend/service/city/CitySearch.java) 등을 정리하여 해당 참조를 모두 제거하였다. 주입 타입과 응답 타입에 필요한 import를 명시하고 컴파일 및 계약 검사를 수행하였다.

## 2. PostgreSQL 및 조회 SQL

### S1. 권한 설명과 실제 부여 범위

[프로비저닝 SQL](../../../infra/provision-backend.sql#L23)의 기존 설명은 저장 키와 근거 메모가 DB 권한에서 제외된다고 명시하였다. 실제로 [42~45행](../../../infra/provision-backend.sql#L42)은 같은 앱 역할에 해당 데이터의 조회 권한을 부여한다. 공개 API와 관리자 작업이 하나의 역할을 공유하며 공개 응답을 구성할 때 내부 필드를 제외한다는 설명으로 정정하였다. 사진 소속을 검사하는 [트리거](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L367) 이름과 함수의 오류 제약 이름도 구분하였다.

[권한 검사](../../../backend/src/test/java/com/tripee/backend/admin/AdminCityRepositoryPostgresTest.java)로 앱 역할의 저장 키·근거 메모 조회 및 감사 이력 수정·삭제 제한을 확인하였다. [공개 상세 응답 검사](../../../backend/src/test/java/com/tripee/backend/admin/DraftWorkflowPostgresTest.java)에서 사진과 검토 출처가 있는 도시의 응답에 `storageKey`, `evidenceNote`, `checkedBy`가 없는지 확인하였다. 권한 부여문은 변경하지 않았다.

### S2. 초기 스키마 구성과 제약의 적용 시점

[schema.sql](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql)은 470행에 테이블 17개, 명시적 인덱스 16개, 함수 4개, 트리거 10개를 정의한다. [Compose](../../../infra/compose.yaml#L15), [격리 DB 테스트](../../../backend/src/test/java/com/tripee/backend/PostgresIntegrationTestBase.java#L31), [PGlite 검사](../../../tools/db-validation/validate.mjs#L5)가 단일 파일을 읽는다. 현재 파일과 선언 순서를 유지하고 주요 제약의 이유와 검사 시점을 설명하는 주석을 추가하였다.

| 위치                                                                                                                    | 추가한 설명                                                                                                                                             |
| ----------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------- |
| [8~14행](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L8)      | 사진 정리 작업의 `next_attempt_at`이 NULL이면 수동 점검 대상으로 보존함. [기존 DB 보완 SQL](../../../infra/provision-backend.sql#L32)과 의미를 일치시킴 |
| [65~164행](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L65)   | 도시가 버전을 가리키고 버전도 도시를 참조하므로 두 버전 테이블 생성 후 도시의 복합 외래 키를 추가함                                                     |
| [108~110행](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L108) | 세 안전 버전 ID를 각각 편집 기준, 편집 중인 안전 초안, 일반 게시 당시의 안전 기록으로 구분함                                                            |
| [153~155행](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L153) | 도시별 미게시 초안 한 건과 안전 초안의 단일 소속을 강제하는 고유 인덱스임. 334행 이후 조회 인덱스와 목적이 다름                                         |
| [282~332행](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L282) | 편집권의 5분 만료 관계는 DB가 검사하고 실제 유효 여부는 요청 시 서비스가 검사함. 감사 참조 ID는 도시 삭제 후에도 유지함                                 |
| [388~451행](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L388) | 같은 트랜잭션에서 게시 표시와 도시 참조를 차례로 변경할 수 있도록 최종 참조 상태 검사를 기본적으로 커밋까지 미룸                                        |

SQL 소스의 설명은 한국어로 통일하였다. DB 메타데이터를 변경하는 `COMMENT ON`과 프로그램이 참조하는 제약 이름, 예외 문자열은 유지하였다.

### S3. 상태 조합과 지연 트리거

- [ck_revision_publication_shape](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L131)는 초안과 게시본 두 분기를 각각 괄호로 구분하고 게시 필수 필드를 한 줄씩 둔다.
- [ck_safety_assessment_shape](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L253)는 공식 발령, 공식 미발령, 현지 주의의 3개 조합을 같은 들여쓰기로 표시한다.
- [ck_audit_action_data](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L316)는 생성·게시의 변경 후 데이터 필수, 삭제·폐기의 변경 전 데이터만 허용, 수정·노출 변경의 전후 데이터 필수를 구분한다. 생성·게시에서 변경 전 데이터를 금지하는 조건을 추가하지 않는다.
- [check_city_pointer_states](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L390)는 대상 도시 결정, 도시 삭제 시 종료, 일반 게시본, 현 초안, 연결되지 않은 초안, 안전 게시본 검사로 구간을 나눈다. `IF`와 `RETURN`을 별도 행에 두고 비교 연산자 앞뒤 공백을 통일한다.

조건식, NULL 처리, 순서, 예외 코드와 `DEFERRABLE` 설정은 유지한다. [제약 검사](../../../tools/db-validation/validate.mjs)와 격리 PostgreSQL 테스트에서 정상·거절 결과 및 실패 제약 이름을 비교한다.

### S4. 안전정보 조회 SQL의 위치와 중첩 구조

[SafetyRepository.current](../../../backend/src/main/java/com/tripee/backend/repository/admin/SafetyRepository.java)에서 실행하는 쿼리를 [safety-current.sql](../../../backend/src/main/resources/sql/safety-current.sql)로 분리하였다. [draft-detail.sql](../../../backend/src/main/resources/sql/draft-detail.sql#L77)과 JSON 필드, 집계, 정렬 및 조인의 들여쓰기를 통일하였다. 기존 SQL과 실행 토큰이 일치하는지 확인하였다. 게시 안전정보가 없는 도시의 기본 객체와 존재하지 않는 도시를 구분하고 UTC 시각과 검토 기록을 검사하였다. 배포용 JAR에 두 SQL 파일이 포함된 것을 확인하였다.

## 3. 검증 결과

- [API 계약](../../backend/api-v1.md), [OpenAPI](../../backend/openapi-v1.json), [DB 제약 정의](../../backend/db-constraints-v1.md), 관련 코드와 테스트를 대조하였다.
- **변경 전** — 기존 동작을 보존하는 테스트를 먼저 작성하였다. 일반 379건, 격리 PostgreSQL 86건이 통과하였다. P1과 P2 적용 직후에도 동일한 결과를 확인하였다.
- **변경 후** — P3 적용 후 위 465건이 통과하였다. 공개 필드 검사와 복사 후 롤백 검사를 보강한 뒤 일반 379건, Docker 격리 PostgreSQL 87건이 통과하였다. 실패·오류·건너뜀은 0건이다. `bootJar` 빌드에 성공하였다.
- **SQL** — 주석과 공백을 제외한 초기 스키마와 프로비저닝 SQL의 실행 토큰을 변경 전후 대조하였다. PGlite 0.5.8의 DB 제약 검사 72건이 모두 통과했고 결과 파일이 변경 전과 일치하였다.
- **계약** — OpenAPI 예시 150건과 MockMvc 응답 236건이 통과하였다. 경로·메서드·응답 상태 53종 및 필수 안전정보 충돌 3개 경로를 확인하였다.
- **범위** — 기존 검수 DB는 읽기 전용으로 점검하였다. 데이터 이관 및 권한 재적용은 수행하지 않았다. 프론트엔드, 성능 최적화, 04번 첫 초안 폐기 정책은 제외하였다.
