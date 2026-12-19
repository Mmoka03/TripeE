# 공개 도시 상세의 단일 SQL 집계

[백엔드 성능 목록](README.md) · 2026-12-17 정리

**서울 준비 중 상세의 p50은 0.60ms, p95는 1.22ms였다.**

## 1. 적용 시점 및 담당 범위

- **적용 시점 및 근거** — 2026-11-23 · `choiht0904`가 작성한 API 통합 커밋 `f82ed1e` 기준. 해당 커밋은 조사 범위 내 최초 구현 시점이다.
- **처리 주체 및 대상** — 공개 상세 요청 `GET /api/v1/cities/{cityId}`에서 PostgreSQL이 도시의 표시 상태에 맞는 응답을 조립한다.
- **구현 위치** — [city-detail.sql](../../../backend/src/main/resources/sql/city-detail.sql)의 `visible_city`, `public_city`, `selected_content`, `content`

## 2. 추진 배경 및 문제점

본문과 안전정보의 조회 시점이 다를 경우 중간에 발생한 게시 작업으로 인해 버전 일관성이 저하될 수 있다. 항목별 출처를 개별 조회할 경우 콘텐츠 수에 비례하여 DB 왕복 횟수가 증가한다.

## 3. 구현 내역 및 처리 절차

공통 테이블 식으로 공개 도시만 본문 처리에 보내고 유형별 표시 순번을 부여한다.

[city-detail.sql](../../../backend/src/main/resources/sql/city-detail.sql#L16) 16~23행 발췌

```sql
), public_city AS (
    SELECT * FROM visible_city WHERE visibility = 'PUBLIC'
), selected_content AS (
    SELECT i.id, i.kind, i.display_order, i.title, i.body,
           row_number() OVER (PARTITION BY i.kind ORDER BY i.display_order) AS position
    FROM public_city c JOIN content_item i ON i.revision_id = c.published_revision_id
    WHERE i.is_selected
), content AS (
```

출처는 하위 쿼리에서 JSON으로 묶고 체험은 앞의 세 개로 제한한다. 다른 하위 항목도 한 문장 안에서 조립하므로 같은 스냅샷을 읽는다.

[city-detail.sql](../../../backend/src/main/resources/sql/city-detail.sql#L27) 27~35행 발췌

```sql
SELECT jsonb_agg(jsonb_build_object(
                   'sourceDocumentId', d.id::text, 'url', d.url, 'title', d.title, 'publisher', d.publisher,
                   'checkedAt', to_char(s.checked_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
               ) ORDER BY d.id)
               FROM content_source s JOIN source_document d ON d.id = s.source_document_id
               WHERE s.content_item_id = i.id AND s.checked_at IS NOT NULL
           )) AS item
FROM selected_content i
WHERE i.kind <> 'EXPERIENCE' OR i.position <= 3
```

## 4. 시간·공간 복잡도 및 처리 비용

B는 최종 상세 JSON의 바이트 수, 각 콘텐츠 유형의 정렬 대상 건수는 nᵢ이다.

- **시간 복잡도** — 결과를 한 번 전송·직렬화하는 비용은 O(B)이다. 유형별 순위를 부여하기 위해 각 그룹을 독립적으로 비교 정렬한다고 가정하면 정렬 비용은 O(Σ nᵢ log(nᵢ + 1))이다. 실제 실행 계획은 전체 정렬 또는 기존 순서를 이용할 수 있다.
- **공간 복잡도** — 완성된 JSON 한 건을 보유하는 공간은 O(B)이다. 정렬 및 하위 집계의 중간 공간은 실행 계획과 메모리 설정에 따라 달라진다.

체험 항목의 3건 제한은 순위 부여 이후 적용된다. SQL 호출 횟수가 한 번이어도 전체 조회 비용은 콘텐츠 및 출처 수에 따라 달라진다.

## 5. 성능 평가 및 한계

상세 데이터 조립은 SQL 한 문장이다. 내부의 하위 쿼리는 여러 번 실행될 수 있다. 준비 중 응답은 공개 본문·안전정보 집계 비용을 대표하지 않는다. 게시 도시의 전후 차이는 미측정이다.

## 6. 검증 방법 및 결과

로컬 Docker PostgreSQL과 백엔드(포트 8080)를 사용하였다. 준비 중 도시 100개를 등록한 후 요청별로 3회 예비 실행하고 20회 순차 측정하였다. 측정 범위에는 HTTP 본문 수신과 JSON 파싱이 포함된다. p50은 중앙값, p95는 95백분위수이다. [조회 API 측정 기록](city-api-baseline.md)에 측정 조건을 명시하였다. 하단 Gradle 명령의 실행 범위는 기능 검증으로 한정된다.

서울 ID로 상세를 요청하였다. 별도로 예시 100개 모두 준비 중 상태와 좌표를 확인하였다. 저장소 검사는 게시 내용과 현재 안전정보 선택, 숨김·삭제 처리, 불완전한 공개 자료 차단을 검증한다.

다음 표는 기존 Gradle XML에 기록된 테스트 클래스별 실행 결과이다. 실행일은 UTC 기준이며, 통과 건수는 클래스 전체의 테스트 수를 의미한다.

| 테스트 코드                                                                                                      | 실행일     | 결과     |
| ---------------------------------------------------------------------------------------------------------------- | ---------- | -------- |
| [CityDetailPostgresTest](../../../backend/src/test/java/com/tripee/backend/city/CityDetailPostgresTest.java)     | 2026-12-16 | 3건 통과 |
| [CityDetailControllerTest](../../../backend/src/test/java/com/tripee/backend/city/CityDetailControllerTest.java) | 2026-12-16 | 8건 통과 |

### 재현 절차

JDK 21 및 Gradle 의존성 캐시가 준비된 환경에서 저장소 루트를 기준으로 다음 명령을 실행한다. 격리 PostgreSQL 검증에는 Docker가 필요하다. 선택 실행은 HTTP 응답 수집 파일을 초기화하므로 계약 검사 전 전체 통합 검사를 다시 실행한다.

```sh
cd backend
./gradlew postgresContainerTest --tests '*CityDetailPostgresTest' --offline --rerun-tasks
./gradlew test --tests '*CityDetailControllerTest' --offline --rerun-tasks
```

## 7. 후속 검증 계획

게시 도시에서 동일한 본문과 사진 수를 유지하고 출처만 늘린다. 실행 계획에서 하위 조회의 loops와 버퍼 읽기를 확인하고 애플리케이션에서 관찰한 응답 시간과 구분한다.
