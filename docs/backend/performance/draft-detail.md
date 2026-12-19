# 관리자 초안 상세의 하위 항목 집계

[백엔드 성능 목록](README.md) · 2026-12-17 정리

**안전 초안을 포함한 초안 상세 조립에 쓰는 SQL은 한 문장이다. 독립적인 시간 측정은 없다.**

## 1. 적용 시점 및 담당 범위

- **적용 시점 및 근거** — 2026-11-23 · `choiht0904`가 작성한 API 통합 커밋 `f82ed1e` 기준. 해당 커밋은 조사 범위 내 최초 구현 시점이다.
- **처리 주체 및 대상** — 관리자가 편집할 초안을 불러올 때 초안 저장소가 리비전과 하위 자료를 읽는다.
- **구현 위치** — [draft-detail.sql](../../../backend/src/main/resources/sql/draft-detail.sql)와 [DraftRepository.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftRepository.java)

## 2. 추진 배경 및 문제점

초안에는 여러 태그, 사진과 콘텐츠가 연결된다. 이 관계들을 일괄적으로 평면 조인하면 행 조합이 많아지고, 애플리케이션이 각 관계를 개별 조회하면 DB 왕복이 필요하다.

## 3. 구현 내역 및 처리 절차

현재 리비전을 기준으로 관계별 하위 조회를 수행한다. 태그 ID를 정렬한 JSON 배열로 만들고 비어 있으면 빈 배열을 반환한다. 사진 메타데이터와 콘텐츠별 출처도 각각 집계한다.

[draft-detail.sql](../../../backend/src/main/resources/sql/draft-detail.sql#L1) 1~8행 발췌

```sql
SELECT jsonb_build_object(
  'cityId', c.id::text, 'revisionId', r.id::text, 'revisionNo', r.revision_no,
  'editVersion', r.edit_version::text, 'nameKo', r.name_ko, 'nameEn', r.name_en,
  'coordinates', CASE WHEN r.latitude IS NULL THEN NULL ELSE jsonb_build_object(
    'latitude', r.latitude, 'longitude', r.longitude) END,
  'tagline', r.tagline, 'baseSafetyRevisionId', r.base_safety_revision_id::text,
  'tagIds', COALESCE((SELECT jsonb_agg(t.tag_id::text ORDER BY t.tag_id)
    FROM revision_tag t WHERE t.revision_id = r.id), '[]'::jsonb),
```

## 4. 시간·공간 복잡도 및 처리 비용

T는 태그 수, P는 사진 수, I는 일반·안전 항목 수, S는 연결된 출처 수, B는 완성된 초안 JSON의 바이트 수이다.

- **시간 복잡도** — 관계별 결과를 한 번씩 순회하여 조립하는 단계의 작업량은 O(T + P + I + S + B)이다. 하위 행 검색, 관계별 정렬 및 DB 내부 JSON 복사 비용은 포함하지 않는다.
- **공간 복잡도** — 완성된 초안 한 건의 보유 공간은 O(B)이다. 관계별 집계 중간 자료는 추가 공간을 사용할 수 있다.

태그와 사진을 독립적으로 집계하면 두 배열의 원소 수는 T + P이다. 동일 리비전의 두 관계를 평면 조인할 경우 양측에 데이터가 있으면 T × P개 조합이 발생한다. 이는 결과 구조의 비교이며 실제 과거 쿼리의 실행 시간 비교는 아니다.

## 5. 성능 평가 및 한계

예를 들어 태그 3개와 사진 4개는 각각의 배열로 반환된다. 두 관계를 직접 조인할 때 생길 수 있는 12개 조합을 애플리케이션에서 다시 나눌 필요가 없다. 이는 구조를 설명하는 예시다. 인증·편집권 확인까지 포함한 요청 전체 SQL 수는 별도로 집계한다.

## 6. 검증 방법 및 결과

격리 DB에서 초안의 읽기와 교체를 확인하고 HTTP 흐름에서 도시 생성, 편집권 획득, 저장과 오래된 버전 거절 뒤 내용 보존을 검사하였다. 저장 성능 실험은 쓰기와 재조회를 포함하므로 그 시간을 상세 조회 시간으로 사용하지 않았다.

다음 표는 기존 Gradle XML에 기록된 테스트 클래스별 실행 결과이다. 실행일은 UTC 기준이며, 통과 건수는 클래스 전체의 테스트 수를 의미한다.

| 테스트 코드                                                                                                             | 실행일     | 결과     |
| ----------------------------------------------------------------------------------------------------------------------- | ---------- | -------- |
| [DraftRepositoryPostgresTest](../../../backend/src/test/java/com/tripee/backend/admin/DraftRepositoryPostgresTest.java) | 2026-12-16 | 4건 통과 |
| [DraftWorkflowPostgresTest](../../../backend/src/test/java/com/tripee/backend/admin/DraftWorkflowPostgresTest.java)     | 2026-12-16 | 1건 통과 |

### 재현 절차

JDK 21 및 Gradle 의존성 캐시가 준비된 환경에서 저장소 루트를 기준으로 다음 명령을 실행한다. 격리 PostgreSQL 검증에는 Docker가 필요하다. 선택 실행은 HTTP 응답 수집 파일을 초기화하므로 계약 검사 전 전체 통합 검사를 다시 실행한다.

```sh
cd backend
./gradlew postgresContainerTest --tests '*DraftRepositoryPostgresTest' --offline --rerun-tasks
./gradlew postgresContainerTest --tests '*DraftWorkflowPostgresTest' --offline --rerun-tasks
```

## 7. 후속 검증 계획

태그·사진·콘텐츠를 한 종류씩 늘리고 초안 읽기만 반복한다. SQL 호출 수, JSON 바이트와 각 집계 하위 계획의 실행 횟수를 확인한다.
