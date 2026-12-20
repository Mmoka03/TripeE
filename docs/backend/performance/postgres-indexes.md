# PostgreSQL 조회 인덱스 설계

[백엔드 성능 목록](README.md) · 2026-12-17 정리

**초기와 API 반영 시점 모두 일반 인덱스 13개다. 속도 개선률은 미측정이다.**

## 1. 적용 시점 및 담당 범위

- **적용 시점 및 근거** — 2026-11-01 · `Mmoka03`의 초기 커밋 `1e791aa`. 11월 23일 `f82ed1e`에서 백엔드 경로로 옮겨졌다.
- **처리 주체 및 대상** — PostgreSQL이 도시·자료 연결·안전 리비전·이력·편집권 조회 계획을 선택할 때 참조한다.
- **구현 위치** — [schema.sql](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql)의 일반 인덱스 구간 · 초기 위치 `db/schema.sql`

## 2. 추진 배경 및 문제점

국가별 도시 검색, 자료를 참조하는 연결 행 탐색, 시간순 이력 조회는 기본 키로 한 건을 찾는 작업과 조건이 다르다. 자주 사용하는 조건에 맞는 접근 경로가 필요하다.

## 3. 구현 내역 및 처리 절차

전체 정의를 역할별로 읽으면 첫 2개는 도시, 다음 5개는 태그·사진·출처 관계, 3개는 안전 리비전 참조, 2개는 감사 이력, 마지막 1개는 만료 시각이다.

[schema.sql](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L335) 335~347행 발췌

```sql
CREATE INDEX ix_city_country ON city(country_id);
CREATE INDEX ix_city_visible ON city(visibility) WHERE visibility <> 'HIDDEN';
CREATE INDEX ix_revision_tag_tag ON revision_tag(tag_id);
CREATE INDEX ix_photo_city ON photo_asset(city_id);
CREATE INDEX ix_revision_photo_asset ON revision_photo(photo_asset_id);
CREATE INDEX ix_content_source_document ON content_source(source_document_id);
CREATE INDEX ix_safety_source_document ON safety_source(source_document_id);
CREATE INDEX ix_safety_base ON safety_revision(base_revision_id) WHERE base_revision_id IS NOT NULL;
CREATE INDEX ix_revision_base_safety ON city_revision(base_safety_revision_id) WHERE base_safety_revision_id IS NOT NULL;
CREATE INDEX ix_revision_history_safety ON city_revision(safety_revision_at_publish_id) WHERE safety_revision_at_publish_id IS NOT NULL;
CREATE INDEX ix_audit_city_time ON audit_event(city_ref_id, occurred_at DESC, id DESC);
CREATE INDEX ix_audit_actor_time ON audit_event(actor_id, occurred_at DESC);
CREATE INDEX ix_lock_expiry ON city_edit_lock(expires_at);
```

숨김 도시를 제외하는 부분 인덱스와 참조값이 있는 행만 담는 부분 인덱스 3개는 조건 밖의 행을 색인하지 않는다. 단, 도시별 감사 인덱스의 두 번째 열은 시각이다. [QuerydslAuditRepository.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/querydsl/QuerydslAuditRepository.java)의 ID 내림차순 정렬에는 별도 정렬이 필요할 수 있다. 만료 시각 인덱스도 도시 ID로 확인하는 편집권 조회와 용도가 다르다.

## 4. 시간·공간 복잡도 및 처리 비용

일반 B-tree 인덱스 한 개에 포함된 항목 수를 N, 연속된 키 범위에서 검사하는 항목 수를 K로 정의한다. 키 크기와 페이지당 수용량이 일정한 경우의 이론적 비용이다.

- **조회 시간** — 선두 열의 조건과 정렬 방향이 일치하는 범위 탐색은 시작점 탐색 O(log N)과 순차 확인 O(K)를 합산하여 O(log N + K)로 추정한다. 테이블 접근, 추가 필터, 조인 및 별도 정렬은 제외한다.
- **저장 공간** — 인덱스별 O(N)이다. 부분 인덱스의 N은 조건을 충족하는 행 수이다. 대상 행의 비율이 일정하면 전체 인덱스와 같은 차수라도 실제 저장 공간은 감소할 수 있다.

감사 이력은 도시 ID 다음에 시각이 배치되어 있으므로 ID 역순 페이지에 해당 범위 탐색 모델을 직접 적용할 수 없다. 실제 비용은 실행 계획으로 판정한다.

## 5. 성능 평가 및 한계

두 버전의 CREATE INDEX 정의가 모두 같다. PK와 UNIQUE는 집계에서 제외하였다. 인덱스가 추가될 때마다 저장 공간과 쓰기 비용이 발생하므로 개수만으로 성능을 평가할 수 없다.

## 6. 검증 방법 및 결과

저장소 루트에서 다음 비교를 실행해 인덱스 정의의 차이가 없음을 확인하였다. 아래 Gradle 테스트는 제한 계정 접근과 도시·감사 조회 결과를 검증한다. 인덱스 사용 여부를 판정하지 않는다.

```sh
git diff 1e791aa:db/schema.sql f82ed1e:backend/db/schema.sql
```

다음 표는 기존 Gradle XML에 기록된 테스트 클래스별 실행 결과이다. 실행일은 UTC 기준이며, 통과 건수는 클래스 전체의 테스트 수를 의미한다.

| 테스트 코드                                                                                                                     | 실행일     | 결과     |
| ------------------------------------------------------------------------------------------------------------------------------- | ---------- | -------- |
| [PostgresConnectionTest](../../../backend/src/test/java/com/tripee/backend/PostgresConnectionTest.java)                         | 2026-12-16 | 2건 통과 |
| [AdminCityRepositoryPostgresTest](../../../backend/src/test/java/com/tripee/backend/admin/AdminCityRepositoryPostgresTest.java) | 2026-12-16 | 4건 통과 |
| [AuditRepositoryPostgresTest](../../../backend/src/test/java/com/tripee/backend/admin/AuditRepositoryPostgresTest.java)         | 2026-12-16 | 6건 통과 |

### 재현 절차

JDK 21 및 Gradle 의존성 캐시가 준비된 환경에서 저장소 루트를 기준으로 다음 명령을 실행한다. 격리 PostgreSQL 검증에는 Docker가 필요하다. 선택 실행은 HTTP 응답 수집 파일을 초기화하므로 계약 검사 전 전체 통합 검사를 다시 실행한다.

```sh
cd backend
./gradlew postgresContainerTest --tests '*PostgresConnectionTest' --offline --rerun-tasks
./gradlew postgresContainerTest --tests '*AdminCityRepositoryPostgresTest' --offline --rerun-tasks
./gradlew postgresContainerTest --tests '*AuditRepositoryPostgresTest' --offline --rerun-tasks
```

## 7. 후속 검증 계획

격리 DB에서 동일한 행 수와 분포를 준비하고 ANALYZE 후 인덱스 유무가 다른 두 복제본의 실행 시간과 읽은 블록 수를 비교한다. 예를 들어 실제 이력이 많은 도시 ID로 아래 1을 교체하고 같은 커서로 반복한다.

```sql
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, action, occurred_at FROM tripee.audit_event
WHERE city_ref_id = 1 AND id < 100000 ORDER BY id DESC LIMIT 21;
```
