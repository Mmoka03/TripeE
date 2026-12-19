# 안전정보 초안의 이전 근거 조회와 출처 일괄 저장

[백엔드 성능 목록](README.md) · 2026-12-17 정리

**출처 100개 조건에서 저장 중앙값은 39.58 → 9.20ms로 76.8% 감소하였다.** SQL은 316 → 19회로 94.0% 감소하였다.

## 1. 적용 시점 및 담당 범위

- **적용 시점 및 근거** — 2026-12-16 · 관리자 보완 작업 기록 기준. 해당 변경의 개별 커밋 작성자는 확인되지 않았다.
- **처리 주체 및 대상** — 관리자가 기존 교토 초안의 단일 안전정보 항목을 다시 저장할 때 백엔드와 PostgreSQL이 처리한다.
- **구현 위치** — [DraftSafetyStore.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftSafetyStore.java)와 [DraftSourceStore.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftSourceStore.java) · `DraftService.replace` 경로

## 2. 추진 배경 및 문제점

이전 안전 리비전에서 출처마다 존재 여부와 동일 근거를 조회한 다음 연결을 개별 삽입하였다. 출처 100개라면 이 세 단계만 300회다. 이전 근거가 여러 건일 때 잘못된 확인 기록을 복사하지 않는 것도 중요하다.

## 3. 구현 내역 및 처리 절차

기존에는 이전 버전 조회에 `s.source_document_id=:source` 조건을 넣어 매번 조회하였다. 이제 `prepareSafety`가 이전 초안 또는 게시본을 선택한 뒤 `previousChecks`에서 해당 리비전 전체를 한 번 읽는다. [SafetyEvidence.java](../../../backend/src/main/java/com/tripee/backend/model/admin/SafetyEvidence.java)가 내용·효력 시각·출처 ID·메모를 비교한다. 같은 키가 여러 번 나오면 확인 기록을 승계하지 않는다.

[DraftSafetyStore.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftSafetyStore.java#L60) 60~80행 발췌

```java
private java.util.List<SafetyInput> prepareSafety(Long previousRevision, JsonNode input) {
  var items = new java.util.ArrayList<SafetyInput>();
  var existing = sourceStore.existingIds(input.get("items"));
  var previous = previousChecks(previousRevision);
  for (int i = 0; i < input.get("items").size(); i++) {
    JsonNode item = input.get("items").get(i);
    var sources = new java.util.ArrayList<DraftSourceStore.Link>();
    for (int j = 0; j < item.get("sources").size(); j++) {
      JsonNode source = item.get("sources").get(j);
      var evidence = SafetyEvidence.from(item, source);
      if (!existing.contains(evidence.sourceId())) {
        throw invalid("/items/" + i + "/sources/" + j + "/sourceDocumentId", "안전정보 출처를 확인해 주세요.");
      }
      var prior = previous.getOrDefault(evidence, Check.NONE);
      sources.add(new DraftSourceStore.Link(evidence.sourceId(), evidence.note(),
          source.get("reviewAction").asString().equals("CONFIRM"), prior.at(), prior.by()));
    }
    items.add(new SafetyInput(item, sources));
  }
  return items;
}
```

예를 들어 메모가 바뀌면 이전 키와 달라져 `Check.NONE`을 사용한다. `insertSafetyItems`는 각 항목을 만든 후 `insertSafety`를 한 번 호출한다.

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

N은 현재 항목의 출처 수, P는 이전 안전 리비전에서 조회한 전체 근거 행 수이다. 단일 항목 재저장, 이전 리비전 존재, N ≥ 1을 전제한다.

- **SQL 실행 횟수** — 출처 존재 확인, 이전 근거 조회, 연결 삽입을 합산하면 3N회에서 3회로 감소한다. 여러 항목을 처리할 경우 앞의 두 조회는 공유하고 출처가 있는 항목마다 삽입을 한 번 실행한다.
- **시간 복잡도** — 근거 키의 길이가 일정한 경우 P개 행의 해시 맵 구성과 N개 요청의 대조에 평균 O(P + N)이 소요된다. 변경 전 개별 쿼리의 내부 탐색 비용은 실행 계획에 따라 달라진다.
- **공간 복잡도** — 이전 근거 맵과 요청 연결 목록에 O(P + N)이 필요하다. 긴 본문과 메모를 처리하는 경우 문자열 크기를 추가로 고려한다.

요청 출처 수가 적은 경우에도 이전 리비전의 근거를 모두 조회한다. P가 크고 N이 작은 조건은 별도 측정 대상이다. 현재 자료만으로 출처 1개 실험의 지연 원인을 특정할 수 없다.

## 5. 성능 평가 및 한계

단일 항목에 출처 N개를 연결한 실험에서 저장당 SQL 실행 횟수는 16 + 3N회에서 19회로 변경되었다. 잠금 대기 중앙값은 100개에서 30.00ms 감소하였다. **출처 1개 조건에서는 3.00 → 4.14ms로 38% 증가**했고 p95와 대기도 증가하였다. 원인은 이 실험만으로 판별할 수 없다.

[12월 16일 측정 기록](2026-12-16-admin-performance.md)에서 해당 조합을 발췌하였다. SQL은 저장당 평균 횟수이고 나머지는 ms다. 숫자는 변경 전 → 후 순서이다.

| 종류     | 출처 수 | SQL 실행 횟수 전 → 후 | 저장 중앙값(ms) 전 → 후 | p95(ms) 전 → 후 | 대기 중앙값(ms) 전 → 후 |
| -------- | ------- | --------------------- | ----------------------- | --------------- | ----------------------- |
| 안전정보 | 1       | 19 → 19               | 3.00 → 4.14             | 3.54 → 4.86     | 4.22 → 5.91             |
| 안전정보 | 10      | 46 → 19               | 6.44 → 4.80             | 8.22 → 6.67     | 7.54 → 5.44             |
| 안전정보 | 100     | 316 → 19              | 39.58 → 9.20            | 40.57 → 11.64   | 40.35 → 10.35           |

## 6. 검증 방법 및 결과

격리 DB에서 새 출처를 1·10·100개씩 만들고 `CONFIRM`으로 최초 저장한다. 이후 `KEEP`으로 5회 준비하고 20회 저장한다. `System.nanoTime`으로 서비스 호출을 재고 정렬한 10·11번째의 평균을 중앙값, 19번째를 p95로 삼았다. HTTP 시간은 제외하였다.

애플리케이션 계정의 `pg_stat_statements` 최상위 SQL 호출 수 차이를 20으로 나누어 산정하였다. 별도 5회는 두 번째 연결이 같은 도시 행에 대기한 `pg_locks.waitstart`부터 첫 연결의 커밋 직전까지 측정한 후 중앙값을 산출하였다. 변경 전 두 종류의 10·100개 조합 4건이 실패하였다. 변경 후 이 경로의 출처 관련 조회 2회, 연결 삽입 1회와 확인 기록 보존을 검사하였다. 아래 명령은 두 종류 모두 실행한다.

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
