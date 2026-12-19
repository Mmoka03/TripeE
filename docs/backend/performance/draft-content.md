# 일반 콘텐츠 초안의 출처 검증과 일괄 저장

[백엔드 성능 목록](README.md) · 2026-12-17 정리

**출처 100개 조건에서 저장 중앙값은 29.34 → 8.82ms로 69.9% 감소하였다.** SQL은 213 → 15회로 93.0% 감소하였다.

## 1. 적용 시점 및 담당 범위

- **적용 시점 및 근거** — 2026-12-16 · 관리자 보완 작업 기록 기준. 해당 변경의 개별 커밋 작성자는 확인되지 않았다.
- **처리 주체 및 대상** — 관리자가 기존 교토 초안의 단일 콘텐츠 항목을 다시 저장할 때 백엔드와 PostgreSQL이 처리한다.
- **구현 위치** — [DraftContentStore.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftContentStore.java)와 [DraftSourceStore.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftSourceStore.java) · `DraftService.replace` 경로

## 2. 추진 배경 및 문제점

기존에는 출처마다 존재 확인과 연결 삽입을 실행하였다. 또 이전 확인 기록을 찾을 때마다 과거 출처 배열을 처음부터 순회하였다. 출처 100개라면 조회와 삽입만 200회이며 이전 배열의 순회 횟수도 최대 100회에 달한다.

## 3. 구현 내역 및 처리 절차

기존 배열 탐색과 변경 후 ID 조회를 비교한다.

변경 전 `868b741`의 `DraftContentStore.java` 98~106행 발췌

```java
JsonNode oldSource = null;
if (old != null) {
  for (JsonNode candidate : old.get("sources")) {
    if (candidate.get("sourceDocument").get("id").equals(source.get("sourceDocumentId"))) oldSource = candidate;
  }
}
boolean preserve = unchanged && oldSource != null
    && oldSource.get("evidenceNote").equals(source.get("evidenceNote"))
    && !oldSource.get("checkedAt").isNull();
```

[DraftContentStore.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftContentStore.java#L106) 106~124행 발췌

```java
var previous = new java.util.HashMap<String, JsonNode>();
if (unchanged) {
  for (JsonNode link : old.get("sources")) {
    previous.put(link.at("/sourceDocument/id").asString(), link);
  }
}
var links = new java.util.ArrayList<DraftSourceStore.Link>();
for (JsonNode source : item.get("sources")) {
  String id = source.get("sourceDocumentId").asString();
  JsonNode oldSource = previous.get(id);
  boolean preserve = oldSource != null
      && oldSource.get("evidenceNote").equals(source.get("evidenceNote"))
      && !oldSource.get("checkedAt").isNull();
  links.add(new DraftSourceStore.Link(Long.parseLong(id), nullable(source.get("evidenceNote")),
      source.get("reviewAction").asString().equals("CONFIRM"),
      preserve ? oldSource.get("checkedAt").asString() : null,
      preserve ? Long.parseLong(oldSource.at("/checkedBy/id").asString()) : null));
}
sourceStore.insertContent(itemId, actorId, links);
```

항목이 그대로일 때만 이전 출처를 한 번 순회해 ID별로 저장한다. 같은 ID라도 근거 메모가 달라지거나 기존 확인 시각이 없으면 승계하지 않는다. `replace`가 기존 연결을 지운 뒤 새 목록을 모아 `insertContent`에 한 번 넘긴다.

공통 저장소는 중복을 제거한 출처 ID 목록을 JSON으로 전달하여 DB에 존재하는 ID 집합을 조회한다. 누락된 ID는 원본 입력 순서에 따라 검증한다. 연결 목록은 `jsonb_to_recordset`을 통해 행 단위로 변환한 후 항목별로 일괄 삽입한다. 빈 목록은 삽입 대상에서 제외하며 기존 스키마를 유지한다.

[DraftSourceStore.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftSourceStore.java#L32) 32~35행 발췌

```java
return Set.copyOf(jdbc.sql("""
    SELECT id FROM source_document
    WHERE id IN (SELECT value::bigint FROM jsonb_array_elements_text(CAST(:ids AS jsonb)))
    """).param("ids", json.writeValueAsString(requested)).query(Long.class).list());
```

[DraftSourceStore.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftSourceStore.java#L41) 41~46행 발췌

```java
private static final String VALUES = """
    SELECT :item, e.id, e.note, CASE WHEN e.confirm THEN CURRENT_TIMESTAMP ELSE e."checkedAt" END,
           CASE WHEN e.confirm THEN :actor ELSE e."checkedBy" END
    FROM jsonb_to_recordset(CAST(:links AS jsonb)) AS e(
      id bigint, note text, confirm boolean, "checkedAt" timestamptz, "checkedBy" bigint)
    """;
```

## 4. 시간·공간 복잡도 및 처리 비용

단일 콘텐츠의 요청 출처 수를 N, 이전 출처 수를 P로 정의한다. 두 출처 목록이 모두 존재하는 경우를 분석한다. ID와 메모의 길이는 고정하고, 해시 자료구조는 평균적인 연산 비용을 적용한다.

| 분석 대상                                 | 변경 전  | 변경 후       |
| ----------------------------------------- | -------- | ------------- |
| 기존 확인 기록 대조 시간                  | O(N × P) | 평균 O(P + N) |
| 대조용 보조 공간                          | O(1)     | O(P)          |
| 출처 존재 확인 및 연결 삽입 SQL 실행 횟수 | 2N회     | 2회(N ≥ 1)    |

기존 구현은 요청 출처마다 이전 배열 전체를 순회하였다. 변경 후에는 이전 출처를 ID별로 한 차례 색인하고 요청 출처마다 한 번 조회한다. 기존 항목의 내용이 동일하고 두 배열의 크기가 각각 100인 경우 기존 ID 비교는 10,000회이며, 변경 후에는 최대 100회 등록과 100회 조회가 필요하다. 해당 수치는 반복 구조를 기준으로 산출한 연산 수이다.

일괄 처리용 ID 집합과 연결 목록을 포함한 추가 공간은 O(P + N)이다. 항목 수까지 증가하면 기존 항목 ID 검색 및 항목별 삽입 비용이 별도로 발생한다. 위 분석은 출처 대조에 한정한다.

## 5. 성능 평가 및 한계

단일 항목에 출처 N개를 연결한 실험에서 저장당 SQL 실행 횟수는 13 + 2N회에서 15회로 변경되었다. 출처 100개 조건에서 잠금 대기 중앙값은 20.87ms 감소하였다. 출처 1개 조건에서는 SQL 수가 같고 저장 중앙값 차이는 0.03ms로 확인되었다.

[12월 16일 측정 기록](2026-12-16-admin-performance.md)에서 해당 조합을 발췌하였다. SQL은 저장당 평균 횟수이고 나머지는 ms다. 숫자는 변경 전 → 후 순서이다.

| 종류   | 출처 수 | SQL 실행 횟수 전 → 후 | 저장 중앙값(ms) 전 → 후 | p95(ms) 전 → 후 | 대기 중앙값(ms) 전 → 후 |
| ------ | ------- | --------------------- | ----------------------- | --------------- | ----------------------- |
| 콘텐츠 | 1       | 15 → 15               | 4.54 → 4.51             | 6.92 → 6.53     | 5.58 → 5.37             |
| 콘텐츠 | 10      | 33 → 15               | 6.05 → 4.05             | 6.72 → 4.71     | 7.20 → 5.32             |
| 콘텐츠 | 100     | 213 → 15              | 29.34 → 8.82            | 31.34 → 10.12   | 30.97 → 10.10           |

## 6. 검증 방법 및 결과

격리 DB에서 새 출처를 1·10·100개씩 만들고 `CONFIRM`으로 최초 저장한다. 이후 `KEEP`으로 5회 준비하고 20회 저장한다. `System.nanoTime`으로 서비스 호출을 재고 정렬한 10·11번째의 평균을 중앙값, 19번째를 p95로 삼았다. HTTP 시간은 제외하였다.

애플리케이션 계정의 `pg_stat_statements` 최상위 SQL 호출 수 차이를 20으로 나누어 산정하였다. 별도 5회는 두 번째 연결이 같은 도시 행에 대기한 `pg_locks.waitstart`부터 첫 연결의 커밋 직전까지 측정한 후 중앙값을 산출하였다. 변경 전 두 종류의 10·100개 조합 4건이 실패하였다. 변경 후 이 경로의 출처 관련 조회 1회, 연결 삽입 1회와 확인 기록 보존을 검사하였다. 아래 명령은 두 종류 모두 실행한다.

다음 표는 기존 Gradle XML에 기록된 테스트 클래스별 실행 결과이다. 실행일은 UTC 기준이며, 통과 건수는 클래스 전체의 테스트 수를 의미한다.

| 테스트 코드                                                                                                               | 실행일     | 결과     |
| ------------------------------------------------------------------------------------------------------------------------- | ---------- | -------- |
| [DraftSaveQueriesPostgresTest](../../../backend/src/test/java/com/tripee/backend/admin/DraftSaveQueriesPostgresTest.java) | 2026-12-16 | 6건 통과 |

### 재현 절차

JDK 21 및 Gradle 의존성 캐시가 준비된 환경에서 저장소 루트를 기준으로 다음 명령을 실행한다. 격리 PostgreSQL 검증에는 Docker가 필요하다. 선택 실행은 HTTP 응답 수집 파일을 초기화하므로 계약 검사 전 전체 통합 검사를 다시 실행한다.

```sh
cd backend
./gradlew postgresContainerTest --tests '*DraftSaveQueriesPostgresTest' -PdraftProfile=true --offline --rerun-tasks
grep 'DRAFT-PROFILE' build/test-results/postgresContainerTest/TEST-*DraftSaveQueriesPostgresTest.xml
```

## 7. 후속 검증 계획

항목 수를 늘리면 항목별 INSERT도 증가한다. 출처 수를 고정하고 항목 수만 바꿔 다시 측정한다. 이전 측정 당시의 중간 작업 트리는 별도 커밋으로 식별되지 않아 위 명령으로는 현재 구현만 재현할 수 있다.
