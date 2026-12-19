# 공개 검색의 결과 제한과 전체 조회 비용

[백엔드 성능 목록](README.md) · 2026-12-17 정리

**서울 검색은 p50 1.06ms, p95 1.30ms였다. DB 조회량 개선은 아직 검증되지 않았다.**

## 1. 적용 시점 및 담당 범위

- **적용 시점 및 근거** — 2026-11-23 · `choiht0904`가 작성한 API 통합 커밋 `f82ed1e` 기준. 해당 커밋은 조사 범위 내 최초 구현 시점이다.
- **처리 주체 및 대상** — 공개 검색 사용자의 요청에서 API가 도시와 국가를 한 목록에 담아 반환한다.
- **구현 위치** — [CitySearchController.java](../../../backend/src/main/java/com/tripee/backend/controller/city/CitySearchController.java)와 [CitySearch.java](../../../backend/src/main/java/com/tripee/backend/service/city/CitySearch.java)의 `fromVisibleCities`

## 2. 추진 배경 및 문제점

표시할 결과 수를 제한해도 검색 후보를 모두 읽는다면 도시 증가에 따라 DB 전송량과 앱 정렬 비용이 증가한다. 현재 남은 비용을 식별하기 위한 분석이다.

## 3. 구현 내역 및 처리 절차

컨트롤러는 검색어와 제한을 검증하고 전체 표시 가능 도시를 전달한다.

[CitySearchController.java](../../../backend/src/main/java/com/tripee/backend/controller/city/CitySearchController.java#L32) 32~33행 발췌

```java
int resultLimit = parseLimit(limit);
return CitySearch.fromVisibleCities(cities.list(null), query, resultLimit);
```

Java는 도시를 순회하며 국가별 도시 수를 세고 도시·국가 이름의 정확 일치, 접두 일치, 부분 일치 순으로 순위를 매긴다. 순위와 유형, ID로 정렬한 뒤 반환 수를 제한한다.

[CitySearch.java](../../../backend/src/main/java/com/tripee/backend/service/city/CitySearch.java#L40) 40~46행 발췌

```java
return new CitySearch(matches.stream()
    .sorted(Comparator.comparingInt(Match::rank)
        .thenComparing(match -> match.result().type())
        .thenComparingLong(Match::id))
    .limit(limit)
    .map(Match::result)
    .toList());
```

## 4. 시간·공간 복잡도 및 처리 비용

N은 조회 대상 도시 수, C는 국가 수, M은 검색에 일치한 도시·국가 후보 수이다. 이름과 검색어 길이가 제한된 조건에서 해시 맵 연산은 평균 O(1)로 산정한다.

| 단계                        | 시간 복잡도                    | 보유 자료                      |
| --------------------------- | ------------------------------ | ------------------------------ |
| 도시 순회 및 국가별 집계    | 평균 O(N)                      | 도시 목록 O(N), 국가 집계 O(C) |
| 국가별 일치 여부 판정       | O(C)                           | 도시·국가 일치 후보 총 O(M)    |
| 전체 후보 정렬 후 결과 제한 | O(M log M) 상한(후보 2개 이상) | 정렬 및 후보 목록 O(M)         |

현재 처리 시간은 평균적인 해시 연산을 가정할 때 O(N + C + M log(M + 1)), 공간은 O(N + C + M)이다. C ≤ N, M ≤ N + C이므로 전체 후보가 일치할 경우 시간 상한은 O(N log N), 공간은 O(N)이다. 일치 결과가 없어도 도시 N건을 순회한다. `limit`은 정렬 이후 적용되므로 후보 수를 제한하지 않는다.

## 5. 성능 평가 및 한계

기본 반환 상한은 10개이고 허용 범위는 1~50개다. 지도에 표시 가능한 도시가 101개이면 10개를 요청해도 101개를 검색 대상으로 읽는다. 일치 결과가 없어도 전체 후보를 순회한다.

## 6. 검증 방법 및 결과

로컬 Docker PostgreSQL과 백엔드(포트 8080)를 사용하였다. 준비 중 도시 100개를 등록한 후 요청별로 3회 예비 실행하고 20회 순차 측정하였다. 측정 범위에는 HTTP 본문 수신과 JSON 파싱이 포함된다. p50은 중앙값, p95는 95백분위수이다. [조회 API 측정 기록](city-api-baseline.md)에 측정 조건을 명시하였다. 하단 Gradle 명령의 실행 범위는 기능 검증으로 한정된다.

검색어는 서울이다. 재현 예시는 `GET /api/v1/search?q=서울&limit=10`이다. 컨트롤러 검사는 기본 상한과 한글 부분 일치, 일치하지 않는 검색어에 대한 빈 목록을 확인한다.

다음 표는 기존 Gradle XML에 기록된 테스트 클래스별 실행 결과이다. 실행일은 UTC 기준이며, 통과 건수는 클래스 전체의 테스트 수를 의미한다.

| 테스트 코드                                                                                                      | 실행일     | 결과     |
| ---------------------------------------------------------------------------------------------------------------- | ---------- | -------- |
| [CitySearchControllerTest](../../../backend/src/test/java/com/tripee/backend/city/CitySearchControllerTest.java) | 2026-12-16 | 9건 통과 |

### 재현 절차

JDK 21 및 Gradle 의존성 캐시가 준비된 환경에서 저장소 루트를 기준으로 다음 명령을 실행한다. 이 단위 검사는 실제 DB 대기 시간이나 외부 서비스 응답 시간을 측정하지 않는다.

```sh
cd backend
./gradlew test --tests '*CitySearchControllerTest' --offline --rerun-tasks
```

## 7. 후속 검증 계획

도시를 100·1,000·10,000개로 늘리고 정확·접두·부분·무결과 검색을 나눈다. DB 필터링 시제품과 기존 코드의 순서와 국가별 개수가 같은지 먼저 확인하고 DB 반환 행 수와 p95를 비교한다.
