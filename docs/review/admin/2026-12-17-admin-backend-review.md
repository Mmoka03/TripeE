# 주간 관리자 백엔드 보강 검토 및 Mac 검증 결과

2026-12-17 · `codex/feature-admin-improvements` 작업 트리

**후속 보강 5건 완료.** [최종 검증 결과](#4-후속-보강-완료-결과)를 참조한다. 1~3절은 보강 전 검토 기록이다.

**이번 주에는 검수 DB 호환성 확보, 안전정보 충돌 응답 보완, 시각 표기 통일, 편집권 인계 및 동시 게시 검증을 권고한다.** 기존 기능 검사는 모두 통과하였다. 아래의 운영 환경 차이와 응답 계약 차이는 별도로 확인하였다. 제품 코드와 기존 DB는 변경하지 않았다.

## 1. 검증 환경과 범위

macOS arm64, JDK 21.0.10, Docker 29.9.3에서 백엔드 테스트를 실행하였다. HTTP 검증은 Spring MockMvc와 격리 PostgreSQL을 사용하였다. 별도 포트에서 실행한 서버 검증이나 브라우저 검수는 포함하지 않았다.

| 실행 항목                   | 결과                                                                                            | 해석                                                                                      |
| --------------------------- | ----------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------- |
| Gradle 일반 검사            | 364건 통과                                                                                      | 실패·오류·건너뜀 0건                                                                      |
| Docker 격리 PostgreSQL      | 56건 통과                                                                                       | 실패·오류·건너뜀 0건. 기존 검수 DB와 스키마가 다름                                        |
| OpenAPI 검증                | 예시 144건, 실제 MockMvc 응답 142건 통과                                                        | 경로·메서드·상태 51종. 선택 필드 누락 및 UTC 표기까지 보장하지 않음                       |
| 기존 검수 DB 읽기 전용 점검 | 도시 110개, 예시 100개, 리비전 연결 오류와 준비 중 필수값 누락 각 0건                           | 유효 잠금 0건, 만료 행 1건. 만료 행은 활성 편집권으로 계산하지 않음                       |
| 과거 감사 이력              | 버전 1 일반 게시 13건 중 안전 버전 참조 차이 6건, 안전 게시 시각·게시자·메타데이터 누락 각 13건 | 기존 기록의 한계로 분류. 현재 게시본 손상으로 단정하거나 과거 사실을 임의로 보정하지 않음 |

## 2. 우선순위별 조치 및 완료 조건

### P1-1. 기존 검수 DB와 사진 정리 작업의 호환성 확보

**환경 차이 확인.** 검수 DB의 `photo_cleanup_job`에는 `storage_key`, `created_at`만 존재하며 대기 행은 0건이다. [사진 정리 쿼리](../../../backend/src/main/java/com/tripee/backend/repository/admin/jpa/PhotoCleanupJobJpaRepository.java#L14)는 조회 시점부터 `next_attempt_at`을 사용한다. 대기 행이 없어도 현재 스키마로는 해당 조회를 실행할 수 없다.

- 새 백엔드를 기존 검수 DB에 연결하기 전에 [기존 프로비저닝 SQL](../../../infra/provision-backend.sql#L33)로 `failure_count`, `next_attempt_at`과 열별 갱신 권한을 적용한다. 별도 신규 마이그레이션 작성은 불필요하다.
- 적용 후 앱 계정으로 대상 조회가 성공하고 두 열에 대한 갱신 권한이 있는지 확인한다. 기존 작업 보존과 재실행 안전성은 [격리 검사](../../../backend/src/test/java/com/tripee/backend/PhotoCleanupProvisioningPostgresTest.java)로 확인한다. 이후 새 서버의 정리 작업 로그를 점검한다.

### P1-2. 안전정보 충돌 시 최신 공개 버전 ID 반환

**명세와 구현 차이 확인.** [API 계약 7절](../../backend/api-v1.md#7-안전정보-독립-게시와-재검토)은 오래된 안전 수정본을 일반 게시할 때 409 `SAFETY_CHANGED`와 현재 안전 버전 ID를 요구한다. [게시 처리](../../../backend/src/main/java/com/tripee/backend/service/admin/DraftService.java#L76)는 충돌 코드와 위반 목록만 전달하고 [오류 응답 처리](../../../backend/src/main/java/com/tripee/backend/common/exception/ApiProblems.java)는 최신 ID를 추가하지 않는다.

수집한 409 중 `SAFETY_CHANGED`는 초안 저장 1건이며 ID가 없었다. 일반 게시의 409는 `DRAFT_VERSION_MISMATCH`였다. 일반 게시의 안전 충돌은 코드 검토로 확인하였으며 해당 HTTP 응답은 이번 실행에서 수집되지 않았다.

1. **테스트 우선** — A가 안전 수정본을 저장하고 B가 안전정보를 독립 게시한 뒤 A가 기존 초안 버전으로 일반 게시한다. 409, 오류 코드, B의 최신 공개 버전 ID를 검증한다. 거절 전후 초안·공개 포인터·편집권·감사 건수가 동일해야 한다.
2. **구현 제안** — [기존 Problem.context](../../../tools/api-contract/build.mjs#L84)에 기반 버전과 현재 공개 버전 ID를 포함한다. 도시 행을 잠근 상태에서 비교한 ID를 사용한다. 초안 저장과 재검토의 동일 오류에도 같은 구조를 권고한다.
3. **계약 검증** — OpenAPI 생성기와 응답 검증기에 해당 오류 전용 조건을 추가한다. 일반 미리보기의 200 및 `canPublish=false`, 독립 게시의 오래된 ETag에 대한 412는 유지한다. 재검토 완료 후 일반 게시가 성공하는 경로까지 확인한다.

### P2-1. 관리자 응답 시각의 UTC 직렬화 통일

**Mac 실행 결과로 확인.** [시각 규칙](../../backend/api-v1.md#L36)은 UTC를 요구한다. 수집된 초안 GET·PUT 200 응답 42건 전부에서 최상위 `updatedAt`이 `+09:00`이었다. 안전정보 200 응답 중 `publishedAt`이 존재하는 3건도 동일하였다. 감사 이벤트의 `occurredAt`은 `Z`였다. 이는 표기 차이이며 저장 시각 자체가 9시간 어긋났다는 증거는 없다.

- [초안 조회 SQL](../../../backend/src/main/resources/sql/draft-detail.sql#L48)과 [안전정보 조회](../../../backend/src/main/java/com/tripee/backend/repository/admin/SafetyRepository.java#L24)는 시각 값을 JSON에 직접 넣는다. [공개 상세](../../../backend/src/main/resources/sql/city-detail.sql#L41)는 UTC를 명시한다.
- 동일한 고정 시각을 UTC와 Asia/Seoul DB 세션에서 각각 조회하는 검사를 먼저 작성한다. 신규 응답은 동일한 UTC 순간과 소수 초 정밀도를 유지하고 null도 보존해야 한다. 입력의 시간대 허용 규칙은 유지한다.
- 공통 직렬화 또는 SQL의 UTC 변환을 적용한다. 출처 확인 시각, 사진 권리 확인 시각, 안전 효력 시각 등 중첩 필드도 검사한다. 기존 감사 원문은 수정하지 않는다.

### P2-2. 편집권 만료 후 인계와 이전 세션의 지연 요청 검증

**추가 테스트 권고.** [기존 동시성 검사](../../../backend/src/test/java/com/tripee/backend/admin/EditLockConcurrencyPostgresTest.java)는 동시 획득과 세션별 반납 등을 다룬다. 동일 도시에서 만료와 인계, 이전 세션의 지연 요청을 연속 실행하는 통합 검사를 추가한다.

- 제어 가능한 시계로 A의 편집권 획득 후 만료 직전·정각을 검사한다. 만료 후 B가 같은 도시를 인수한다.
- A의 늦은 갱신·저장·반납 요청을 각각 거절하고 A가 로그아웃한 뒤에도 B의 편집권이 유지되는지 확인한다. B의 갱신과 정상 저장이 성공하며 A의 요청으로 새 이력이 생성되지 않아야 한다.
- [편집권 서비스](../../../backend/src/main/java/com/tripee/backend/service/admin/EditLockService.java#L117)의 기존 토큰 조건부 삭제가 위 조건을 충족하면 테스트만 추가한다.

### P2-3. 동일 안전정보 ETag로 동시 게시 검증

**추가 테스트 권고.** [기존 흐름 검사](../../../backend/src/test/java/com/tripee/backend/admin/DraftWorkflowPostgresTest.java#L224)는 순차적으로 오래된 ETag를 재사용한다. [안전정보 서비스](../../../backend/src/main/java/com/tripee/backend/service/admin/SafetyService.java)는 세션 동기화와 도시 행 잠금을 함께 사용하므로 서로 다른 세션과 DB 연결로 검사한다.

- 같은 ETag를 읽은 두 관리자가 서로 다른 유효한 요청을 동시에 제출하도록 시작 시점을 동기화한다.
- 성공 200 한 건과 412 `SAFETY_VERSION_MISMATCH` 한 건, 안전 버전 및 `SAFETY_PUBLISH` 이벤트 각각 1건 증가를 확인한다. 공개 안전 포인터는 성공한 요청과 일치하고 일반 초안·노출 상태·기존 편집권은 유지되어야 한다.

## 3. Mac 재검증 절차

저장소 루트에서 Docker 실행 상태와 JDK 21, Gradle 캐시를 확인한다. API 검증 도구는 잠금 파일 버전의 의존성이 필요하다. 이번 검토에서는 임시 디렉터리에 도구와 입력을 복사하여 실행하였다.

```sh
(cd backend && ./gradlew test postgresContainerTest --offline --no-daemon --rerun-tasks)
node tools/api-contract/validate.mjs
node tools/api-contract/verify-integration.mjs
node tools/admin-review/check-postgres.mjs
```

격리 테스트가 새로 생성한 응답 파일을 사용한다. 기존 DB 점검 도구는 데이터 정합성 검사용이며 사진 정리 열은 별도 확인이 필요하다. 이번 검토에서는 검수 DB의 읽기 전용 트랜잭션에서 다음 SQL을 추가 실행하였다.

```sql
SELECT column_name FROM information_schema.columns
WHERE table_schema='tripee' AND table_name='photo_cleanup_job'
ORDER BY ordinal_position;
SELECT count(*) FROM tripee.photo_cleanup_job;
```

이번 주 완료 기준은 기존 환경의 호환성 확인, 두 응답 계약 차이 해소, 두 동시성 시나리오의 회귀 검사 통과이다. 04번 첫 초안 폐기 정책은 기존 보류 상태를 유지한다.

## 4. 후속 보강 완료 결과

2026-12-17 · Mac 검수 환경에 적용한 결과이다.

| 항목               | 변경 내용 및 검증 결과                                                                                                                                                                                                                                                                            |
| ------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| P1-1 기존 검수 DB  | `tripee-admin-review`에서 기존 프로비저닝을 실행하였다. 앱 역할로 재시도 열 2개 갱신 허용, 저장 키 갱신 불허, 정리 대상 조회 0건을 확인하였다. 기존 도시 110개와 예시 100개를 유지하였으며 연결 오류는 0건이다.                                                                                   |
| P1-2 안전정보 충돌 | 초안 저장·일반 게시·안전 재검토의 409 `SAFETY_CHANGED`에서 [기존 오류 예시](../../backend/api-v1.md#L245)에 맞춰 `context.expectedSafetyRevisionId`와 `context.currentSafetyRevisionId`를 반환한다. 공개 버전이 없는 시점은 null로 표시한다. 세 경로의 응답을 필수 계약 검증 대상으로 추가하였다. |
| P2-1 UTC 표기      | 초안·안전 조회 SQL에서 시각을 UTC로 변환한다. UTC 및 Asia/Seoul DB 세션에서 동일한 순간, 소수 초 6자리, null 및 하위 출처 시각을 검증하였다. 입력의 시간대 허용과 과거 감사 원문은 유지하였다.                                                                                                    |
| P2-2 편집권 인계   | [인계 검사](../../../backend/src/test/java/com/tripee/backend/admin/EditLockConcurrencyPostgresTest.java)는 만료 1ms 전과 정각을 구분한다. 이전 관리자의 갱신·저장·반납은 거절되었고 로그아웃 시 편집권 정리 후에도 새 소유자의 갱신과 저장이 성공하였다.                                         |
| P2-3 동시 게시     | [동시 게시 검사](../../../backend/src/test/java/com/tripee/backend/admin/AdminWriteGuardsPostgresTest.java)는 두 세션에서 동일 ETag로 서로 다른 요청을 동시에 시작하였다. 200과 412가 각각 한 건이며 안전 버전 및 게시 이력은 각 한 건이다. 일반 초안·노출 상태·편집권을 유지하였다.              |

**자동 검사** — `./gradlew test postgresContainerTest bootJar --offline --no-daemon --rerun-tasks` 실행 결과 일반 364건, 격리 PostgreSQL 61건을 통과하였다. 실패·오류·건너뜀은 0건이다. OpenAPI 예시 150건과 수집 응답 159건(경로·메서드·상태 52종)의 계약 검증을 통과하였다. 기존 deprecated·unchecked 컴파일 경고는 남아 있다.

**실서버 확인** — Mac 로컬 임시 포트에서 JAR을 기동하였다. 도시 목록과 관리자 CSRF 조회에서 HTTP 200을 확인하였다. 사진 정리 스케줄이 신규 열을 사용하는 쿼리를 한 번 실행하였고 오류 로그 없이 서버를 종료하였다. 대기열이 비어 있어 파일 삭제 및 재시도는 격리 테스트로 검증하였다. 이후 충돌 응답의 필드명을 기존 명세에 맞춘 최종 변경은 JAR 재빌드와 전체 자동 검사로 검증하였다.
