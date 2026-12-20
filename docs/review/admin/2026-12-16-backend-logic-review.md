# 관리자 백엔드·PostgreSQL 보강 제안

2026-12-16 · `codex/feature-admin-improvements`

**가장 먼저 안전정보의 출처 확인 기록을 보강한다.** 이미 확인한 항목을 복제하면 두 항목이 모두 확인된 상태로 게시됐다. 같은 내용을 한 번 더 게시하자 두 항목이 모두 미확인으로 판정됐다. 그다음에는 게시 이력에 실제 게시 결과를 남기고, 준비 중인 도시가 초안 저장만으로 공개 목록에서 빠지지 않게 한다.

## 1. 우선순위

| 순서 | 시점                | 보강할 동작                          | 판단 근거                                                     | DB 변경 제안                     |
| ---- | ------------------- | ------------------------------------ | ------------------------------------------------------------- | -------------------------------- |
| 1    | P1 · 다음 배포 전   | 안전정보 출처 확인 기록 유지         | 같은 내용의 반복 저장으로 확인 상태와 게시 가능 여부가 달라짐 | 기존 테이블 유지, 매칭 로직 수정 |
| 2    | P1 · 다음 배포 전   | 게시 감사 기록 완성                  | 검수 DB에서도 이력과 안전 버전의 참조 차이 확인               | 기존 감사 열과 JSON 버전 활용    |
| 3    | P1 · 다음 배포 전   | 준비 중 도시의 이름·좌표 유지        | 관리자 상태를 유지한 채 공개 목록에서 사라짐                  | 저장 트랜잭션에 조건 추가        |
| 4    | P2 · 정책 결정 후   | 첫 초안 폐기 후 재작성               | 기존 도시 ID로 일반 콘텐츠 편집 재개 불가                     | 폐기 조건 또는 버전 할당 변경    |
| 5    | P2 · 입력 검증 보완 | 안전정보 유효기간 정밀도             | 입력 검사를 통과한 값이 DB 제약에서 실패                      | 기존 CHECK 유지                  |
| 6    | P2 · 운영 보완      | 사진 삭제 재시도                     | 앞선 실패 100건이 다음 정상 작업을 계속 막을 수 있음          | 재시도 시각·횟수 등 추가 검토    |
| 7    | P3 · 후속 정리      | 게시·삭제 후 세션의 편집권 정보 정리 | DB 잠금이 사라진 뒤 세션에 도시별 정보 잔류                   | 세션 정리 로직 수정              |
| 8    | 측정 후 판단        | 초안 저장 시 반복 조회               | 항목별 SQL 확인, 실제 지연은 미측정                           | 측정 후 일괄 조회 여부 결정      |

1~3번은 현재 PostgreSQL과 세션 구조에서 해결할 수 있다. 우선순위는 공개 정보와 감사 기록에 미치는 영향, 재현 여부, 복구 가능성을 기준으로 정했다. 발생 빈도는 운영 환경에서 측정하지 않았다.

## 2. 확인 결과

- **정규 검사** — `backend`에서 `./gradlew test postgresContainerTest --offline --no-daemon --rerun-tasks`를 실행했다. 일반 364건과 격리 PostgreSQL 30건이 통과했고 실패·오류·건너뜀은 모두 0건이었다.
- **추가 재현** — 별도 Docker PostgreSQL 18.6에서 임시 테스트 10건으로 아래 동작을 확인했다. 현재 동작을 확인하도록 작성한 검사이므로 통과가 결함 해결을 의미하지 않는다. 관리자 서비스·저장소와 모의 HTTP 세션을 사용했다. 사진 정리는 임시 디렉터리에서 실행했다. 이 시나리오들은 정규 테스트 수에 포함하지 않았다.
- **기존 검수 DB** — `tripee-admin-review`에 읽기 전용 집계만 실행했다. 도시 110개 중 준비 중 100개, 표시 정보가 빠진 준비 중 도시 0개, 일반 초안과 게시본이 모두 없는 도시 0개였다. 안전정보 출처 연결은 총 2건으로 중복 조합은 없었고 사진 정리 대기는 0건이었다.
- **게시 이력** — 검수 DB의 일반 게시 이벤트 13건 중 6건에서 `safety_revision_ref_id`와 `after_data.safety.revisionId`가 달랐다. 누락된 값도 차이에 포함했다. 13건 모두 JSON의 안전정보 게시 시각이 없었다. 이 수치는 이벤트 수이며 현재 공개 데이터의 손상 건수로 해석할 수 없다.

## 3. 다음 배포 전 권고

### 1. 안전정보 출처 확인은 이전 근거 하나에 새 근거 하나만 연결

**재현 2건** — 출처와 근거 메모가 있는 항목 하나를 `CONFIRM`으로 저장했다. 그 뒤 표시 순서만 1과 2로 다르게 한 동일 항목 두 개를 `KEEP`으로 보냈다. 각 요청은 직전 버전을 사용했다.

| 경로               | 두 항목으로 늘린 첫 요청             | 동일 내용을 다시 제출                                |
| ------------------ | ------------------------------------ | ---------------------------------------------------- |
| 일반 초안 저장     | 두 항목 모두 기존 확인 시각을 받음   | 두 항목 모두 확인 시각이 사라짐                      |
| 안전정보 독립 게시 | 두 항목 모두 확인된 상태로 게시 성공 | `SOURCE_UNCHECKED` 2건으로 거절, 직전 게시 버전 유지 |

[DraftSafetyStore](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftSafetyStore.java#L53)는 새 근거마다 이전 항목의 내용·출처·메모를 비교한다. [확인된 후보가 하나일 때만](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftSafetyStore.java#L127) 이전 기록을 복사한다. 새 항목 두 개가 같은 후보를 각각 가져가고, 다음 저장에서는 이전 후보가 두 개여서 어느 쪽도 유지하지 못한다. [게시 검증](../../../backend/src/main/java/com/tripee/backend/service/admin/PublicationValidator.java#L48)은 각 항목의 확인 시각과 메모를 사용한다.

**제안** — 한 요청 안에서 중복된 동일 근거는 두 번째 위치에 422를 반환하는 방식을 권장한다. 동일한 출처를 서로 다른 내용에 쓰는 경우는 허용한다. 기존 중복 자료처럼 일대일 대응이 불확실할 때는 명시적 재확인을 받는다. 표시 순서는 식별 기준에서 뺀다. 중복 거절은 신규 정책이므로 [검토 규칙](../../backend/api-v1.md#L169)과 [OpenAPI](../../backend/openapi-v1.json)에 함께 반영한다.

**완료 기준** — 초안 저장·안전 재검토·독립 게시에서 동일한 규칙을 적용한다. 순서 교환과 동일 내용 재저장은 확인자·확인 시각을 보존한다. 본문이나 근거가 달라지면 재확인 전까지 이전 기록을 상속하지 않는다. 거절된 요청은 데이터·버전·감사 이벤트를 변경하지 않는다.

### 2. 감사 기록에 게시가 끝난 시점의 데이터를 저장

**재현 3건**

1. 최초 게시에서 안전정보를 수정하지 않으면 실제로는 새 안전 버전이 생기지만 일반 게시 이력의 `safety.revisionId`는 비어 있었다.
2. 안전 수정본을 포함해 게시하면 버전 ID는 일치했다. 두 게시 경로 모두 실제 안전 버전에 있는 게시 시각·게시자가 이력의 `safety`에서 누락됐다.
3. 일반 게시본이 있는 상태에서 안전정보만 따로 게시하면 `SAFETY_PUBLISH` 이벤트의 `revision_ref_id`가 비었다.

[게시 저장소](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftPublicationStore.java#L21)는 게시 전 미리보기의 안전정보를 그대로 기록한다. [과거 버전 조회](../../../backend/src/main/java/com/tripee/backend/repository/admin/querydsl/QuerydslAuditRepository.java#L78)는 이 JSON을 반환한다. [독립 게시 감사 등록](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftSafetyStore.java#L86)에는 당시의 일반 게시본 ID가 없다. 또한 [초안 조회 SQL](../../../backend/src/main/resources/sql/draft-detail.sql#L1)에는 국가명과 태그 문구가 없고 태그 ID만 있다. [감사 이력 명세](../../backend/erd-v2.md#L317)는 당시 표시 정보를 요구한다.

**제안** — 포인터를 전환한 뒤 같은 트랜잭션에서 확정한 안전 버전 ID로 게시 결과를 읽어 기록한다. 국가명과 태그 문구도 함께 저장한다. 독립 안전 게시에는 그 시점의 일반 게시본 ID를 남기고, 게시본이 없으면 NULL을 유지한다. JSON 구조가 바뀌면 `snapshot_schema_version`으로 구분한다. [감사 로그 변경 금지 규칙](../../backend/db-constraints-v1.md#L156)에 따라 기존 행은 보존한다. 과거 값이 없을 때 현재 안전정보를 대신 표시하면 이력이 왜곡되므로 당시 참조로 확인되는 정보만 보완한다.

**완료 기준** — 최초 게시·기존 안전정보 유지·안전 수정본 동시 게시·독립 게시에서 감사 참조와 게시 결과를 대조한다. 이후 안전정보가 바뀌거나 도시가 삭제돼도 당시 감사 내용을 해석할 수 있어야 한다. 감사 저장이 실패하면 포인터 전환과 잠금 해제도 롤백한다.

### 3. 준비 중 상태를 유지하려면 표시 정보도 유지

**재현 1건** — 게시본이 없는 도시를 이름과 좌표가 있는 상태에서 `PREPARING`으로 전환했다. 공개 목록에 있던 도시의 초안에서 좌표만 NULL로 저장하자 관리자 상태는 그대로였고 공개 목록 조회에서는 빠졌다.

[상태 전환](../../../backend/src/main/java/com/tripee/backend/service/admin/AdminCityService.java#L64)에서는 표시 가능 여부를 확인한다. [초안 교체](../../../backend/src/main/java/com/tripee/backend/service/admin/DraftService.java#L122)는 이 조건을 다시 검사하지 않는다. [DB 제약](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L75)은 버전 참조의 존재를 확인하며 [공개 목록](../../../backend/src/main/java/com/tripee/backend/repository/city/querydsl/QuerydslCityListRepository.java#L32)은 국·영문명과 좌표가 모두 있어야 반환한다.

**제안** — 도시 행을 잠그고 편집권과 버전을 확인한 뒤, `PREPARING`이고 일반 게시본이 없을 때만 저장 예정인 이름과 좌표를 검사한다. 비어 있으면 기존 `409 PREPARING_REQUIRES_REVISION`의 적용 범위를 저장에도 명시하고 먼저 비공개로 전환하도록 안내한다. [표시 정보 검증 책임](../../backend/db-constraints-v1.md#L98)을 상태 전환과 초안 저장에서 공유한다.

**완료 기준** — 국문명·영문명·좌표를 각각 지우는 요청이 거절되고 기존 목록, 초안, ETag, 감사 기록이 유지된다. 비공개 도시나 표시 가능한 게시본이 따로 있는 도시는 미완성 초안을 계속 저장할 수 있다.

## 4. 후속 보강과 정책 결정

### 4. 최초 게시 전 마지막 초안 폐기

**재현 1건** — 신규 비공개 도시에서 첫 초안을 폐기하면 도시만 남았다. 같은 ID로 초안 생성을 요청하면 `DRAFT_NOT_AVAILABLE`이 반환됐다. [현재 생성 계약](../../backend/api-v1.md#L130)은 공개본 복사만 정의한다. [폐기 조건](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftRepository.java#L160)과 [생성 조건](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftRepository.java#L37)을 함께 적용했을 때 작업을 재개할 경로가 없다.

**권장 정책** — 게시본이 없는 도시에서는 유일한 초안 폐기를 막고, 도시 삭제는 별도 명시적 동작으로 유지한다. 이 경우 기존 204 성공 조건이 달라지므로 API에 409 사유를 추가한다. 폐기를 허용해야 한다면 같은 도시 ID로 빈 초안을 다시 만드는 경로를 제공한다. 이때 [최초 생성 이력](../../../backend/src/main/java/com/tripee/backend/repository/admin/jdbc/JdbcAdminCityCommands.java#L46)에는 `revisionNo`가 없으므로 폐기 이력의 번호까지 확인해 [버전 번호 재사용](../../backend/db-constraints-v1.md#L100)을 방지한다.

### 5. 안전정보 유효기간 검증

**재현 1건** — 같은 초의 시작과 종료를 각각 `.0000001Z`, `.0000002Z`로 입력하면 [Java 시간 비교](../../../backend/src/main/java/com/tripee/backend/service/admin/DraftWriteValidator.java#L97)를 통과한 뒤 [DB 제약](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L264)에서 `ck_safety_effective` 오류가 났다. [PostgreSQL 18의 타임스탬프 정밀도](https://www.postgresql.org/docs/18/datatype-datetime.html)는 1마이크로초다. [공통 예외 처리](../../../backend/src/main/java/com/tripee/backend/common/exception/ApiProblems.java#L75)상 500으로 처리될 수 있다. 이 사례의 HTTP 응답은 직접 측정하지 않았다.

**제안** — 소수 초 6자리를 초과한 입력은 해당 필드에 422로 반환하도록 계약에 명시한다. 동일 시각·시간대 차이·정상 1마이크로초 간격·7자리 이상 입력을 함께 검사한다. 초안·독립 게시·재검토에 맞는 오류 경로를 유지한다.

### 6. 사진 정리 작업의 연속 실패

**재현 1건** — 임시 디렉터리에 삭제에 실패하는 항목 100개와 삭제 가능한 파일 1개를 시간순으로 준비했다. 정리 작업을 두 번 실행해도 101번째 파일이 남았다. [대상 조회](../../../backend/src/main/java/com/tripee/backend/repository/admin/jpa/PhotoCleanupJobJpaRepository.java#L14)는 생성 시각순이고 [조회 한도](../../../backend/src/main/java/com/tripee/backend/repository/admin/jpa/JpaPhotoCleanupRepository.java#L19)는 100건이다. [실패 처리](../../../backend/src/main/java/com/tripee/backend/service/admin/PhotoCleanupService.java#L28)는 실패 건을 다음 조회에서 미루지 않는다.

**제안** — `photo_cleanup_job`에 시도 횟수와 다음 시도 시각을 추가해 실패한 작업의 재시도 간격을 늘린다. 영구 실패는 별도 확인 대상으로 남긴다. [초기 스키마](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L8)와 기존 DB 적용 절차, [앱 계정 권한](../../../infra/provision-backend.sql#L28)을 함께 검토한다. 현재 권한에는 이 테이블의 UPDATE가 없다. 정상 파일은 다음 실행에서 처리되고 참조 중인 파일은 계속 제외돼야 한다.

### 7. 편집권의 DB 상태와 세션 정보 정리

**재현** — 2번의 일반 게시 2건과 별도 도시 삭제 1건에서 DB 잠금은 해제됐지만 모의 HTTP 세션의 도시별 연결 정보는 남았다. 삭제 사례에서는 세션 정리 호출 후 사라졌다. [소유권 확인](../../../backend/src/main/java/com/tripee/backend/service/admin/EditLockService.java#L126)은 DB의 유효한 잠금을 요구하므로 잔류 정보만으로 편집할 수 있다는 의미는 없다. [세션 정리](../../../backend/src/main/java/com/tripee/backend/service/admin/EditLockService.java#L100)는 남은 도시마다 잠금 조회와 조건부 삭제를 시도한다.

**제안** — 게시·삭제가 커밋된 뒤 해당 작업의 연결 정보만 제거한다. 롤백 시에는 유지하고, 같은 도시에서 재획득한 새 편집권은 지우지 않는다. 여러 도시를 한 세션에서 연속 처리한 뒤 종료할 때 불필요한 SQL이 남는지 확인한다.

### 8. 초안 저장 성능은 도시당 데이터 양으로 측정

[일반 콘텐츠 저장](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftContentStore.java#L18)은 태그·사진·출처별로 유효성을 조회하고, [안전정보 저장](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftSafetyStore.java#L53)은 출처별로 존재 여부와 이전 검토 기록을 조회한다. 이 처리는 [도시 행 잠금 구간](../../../backend/src/main/java/com/tripee/backend/service/admin/EditLockService.java#L113)에 있다. 도시 예시 100개의 정합성 검사에서는 한 도시의 저장 비용을 측정하지 않았다.

한 도시의 출처 연결 수를 1·10·100개로 바꿔 같은 저장 요청의 SQL 수, 응답 시간 중앙값과 상위 5% 경계값(p95), 잠금 대기 시간을 비교한다. 지연이 확인되면 출처 ID 일괄 조회와 이전 검토 기록 일괄 로딩을 우선 검토한다. 기존 오류 경로와 검토 결과를 유지하는지 함께 비교한다.

## 5. 보강 후 검증 방법

1. 앞의 재현 조건을 정규 테스트로 옮겨 수정 전 실패와 수정 후 성공을 확인한다. [기존 출처 테스트](../../../backend/src/test/java/com/tripee/backend/admin/DraftRepositoryPostgresTest.java)에는 중복·순서 변경을, [이력 테스트](../../../backend/src/test/java/com/tripee/backend/admin/AuditRepositoryPostgresTest.java)에는 실제 게시 결과와의 대조를 추가한다.
2. [HTTP 통합 테스트](../../../backend/src/test/java/com/tripee/backend/admin/DraftWorkflowPostgresTest.java)에서 최신 ETag를 사용한 정상·거절 경로와 실패 시 전체 롤백을 확인한다. 계약이 바뀌면 API 문서·생성기·OpenAPI 예시도 함께 검증한다.
3. [검수 DB 검사 도구](../../../tools/admin-review/check-postgres.mjs)에 표시 정보 누락과 게시 이력 불일치 통계를 추가한다. 아래 SQL은 기존 검수 자료와 비교하는 용도다. 과거 감사 로그와 새 형식의 검사 결과를 구분한다. 2026-12-16 검수 DB에서 아래 SQL을 실행해 스냅샷 버전 1의 게시 13건, ID 차이 6건, 시각 누락 13건을 재확인했다.

```sql
BEGIN READ ONLY;
SET LOCAL search_path TO tripee;

SELECT count(*) FILTER (WHERE c.visibility = 'PREPARING'
                         AND (r.id IS NULL OR r.name_ko IS NULL OR r.name_en IS NULL
                              OR r.latitude IS NULL OR r.longitude IS NULL)) AS missing_basics,
       count(*) FILTER (WHERE c.draft_revision_id IS NULL
                         AND c.published_revision_id IS NULL) AS no_general_revision
FROM city c
LEFT JOIN city_revision r
  ON r.id = coalesce(c.published_revision_id, c.draft_revision_id) AND r.city_id = c.id;

SELECT snapshot_schema_version, count(*) AS publications,
       count(*) FILTER (WHERE safety_revision_ref_id::text IS DISTINCT FROM
                         (after_data #>> '{safety,revisionId}')) AS safety_id_diff,
       count(*) FILTER (WHERE after_data #>> '{safety,publishedAt}' IS NULL) AS missing_safety_time
FROM audit_event
WHERE action = 'PUBLISH'
GROUP BY snapshot_schema_version;
COMMIT;
```

이번 조사는 백엔드·PostgreSQL에 한정했다. 제품 코드, 정규 테스트, DB 구조와 기존 검수 데이터는 변경하지 않았다.
