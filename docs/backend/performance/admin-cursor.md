# 관리자 목록의 ID 커서 페이지 처리

[백엔드 성능 목록](README.md) · 2026-12-17 정리

**관리자 도시 첫 20개 응답은 p50 1.56ms, p95 2.35ms였다.**

## 1. 적용 시점 및 담당 범위

- **적용 시점 및 근거** — 2026-11-23 · `choiht0904`가 작성한 API 통합 커밋 `f82ed1e` 기준. 해당 커밋은 조사 범위 내 최초 구현 시점이다.
- **처리 주체 및 대상** — 관리자가 도시·출처·감사 목록에서 다음 페이지를 요청할 때 API와 저장소가 처리한다.
- **구현 위치** — [QuerydslAdminCityRepository.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/querydsl/QuerydslAdminCityRepository.java), [JpaSourceRepository.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/jpa/JpaSourceRepository.java), [SourceServiceImpl.java](../../../backend/src/main/java/com/tripee/backend/service/admin/SourceServiceImpl.java), [AuditService.java](../../../backend/src/main/java/com/tripee/backend/service/admin/AuditService.java), [QuerydslAuditRepository.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/querydsl/QuerydslAuditRepository.java)

## 2. 추진 배경 및 문제점

목록이 커지면 매번 전체 건수를 세거나 이전 페이지의 행을 다시 건너뛰는 비용이 커질 수 있다. 화면에 필요한 것은 다음 페이지의 존재 여부다.

## 3. 구현 내역 및 처리 절차

도시 목록은 마지막 ID보다 작은 행으로 범위를 좁히고 한 행을 더 읽는다.

[QuerydslAdminCityRepository.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/querydsl/QuerydslAdminCityRepository.java#L46) 46~50행 발췌

```java
public List<City> list(Long before, String state, String query, int limit) {
  return selectCity().where(before == null ? null : C.id.lt(before),
          state.isEmpty() ? null : C.visibility.eq(state), search(query))
      .orderBy(C.id.desc()).limit((long) limit + 1).fetch().stream().map(this::map).toList();
}
```

출처와 감사 목록은 서비스가 1을 더해 저장소에 넘긴다. 저장소에서 상한을 중복 조정할 경우 요청 크기보다 두 행을 추가 조회하게 된다.

[SourceServiceImpl.java](../../../backend/src/main/java/com/tripee/backend/service/admin/SourceServiceImpl.java#L74) 74~76행 발췌

```java
var results = sources.list(before, query, limit + 1);
boolean more = results.size() > limit;
var items = more ? results.subList(0, limit) : results;
```

예를 들어 20개씩 조회해 마지막으로 반환한 ID가 81이면 다음 조건은 `id < 81`이다. 21번째 행은 다음 페이지 판정에만 쓰고 응답에는 담지 않는다.

## 4. 시간·공간 복잡도 및 처리 비용

N은 인덱스 항목 수, L은 요청 페이지 크기, K는 결과를 확보하기 위해 실제 검사한 인덱스 항목 수이다.

- **DB 탐색 시간** — ID 순서와 부합하는 B-tree 범위 탐색을 적용하면 O(log N + K)이다. 추가 필터가 없고 충분한 결과가 있으면 K는 L + 1에 근접한다. 검색 조건의 선택도에 따라 K는 N까지 증가할 수 있다.
- **애플리케이션 시간·공간** — 행 크기가 일정할 때 최대 L + 1건의 변환 및 응답 목록 구성은 각각 O(L)이다. L의 계약상 상한은 100이다.

동일한 인덱스를 순차 탐색하며 앞의 D개 결과를 건너뛰는 OFFSET 방식에는 D개 결과를 통과하는 비용이 추가된다. 이 비교는 가정에 따른 분석이며 실제 이전 구현의 측정값은 없다.

## 5. 성능 평가 및 한계

관리자 클라이언트 처리까지 포함한 단일 버전 기준값이다. 기본 20개, 최대 100개 요청에 저장소 반환 상한은 각각 21·101행이다. 내부 스캔 행 수는 이보다 많을 수 있다. 기존 OFFSET 방식과의 비교값이나 출처·감사 목록 응답 시간은 없다.

## 6. 검증 방법 및 결과

로컬 Docker PostgreSQL과 백엔드(포트 8080)를 사용하였다. 준비 중 도시 100개를 등록한 후 요청별로 3회 예비 실행하고 20회 순차 측정하였다. 측정 범위에는 HTTP 본문 수신과 JSON 파싱이 포함된다. p50은 중앙값, p95는 95백분위수이다. [조회 API 측정 기록](city-api-baseline.md)에 측정 조건을 명시하였다. 하단 Gradle 명령의 실행 범위는 기능 검증으로 한정된다.

관리자 세션으로 `GET /api/v1/admin/cities`를 호출해 전체 109개를 6페이지, 준비 중 100개를 5페이지로 순회하였다. 중복과 누락이 없고 필터가 다른 커서는 400으로 거부되었다.

다음 표는 기존 Gradle XML에 기록된 테스트 클래스별 실행 결과이다. 실행일은 UTC 기준이며, 통과 건수는 클래스 전체의 테스트 수를 의미한다.

| 테스트 코드                                                                                                                     | 실행일     | 결과     |
| ------------------------------------------------------------------------------------------------------------------------------- | ---------- | -------- |
| [AdminCityRepositoryPostgresTest](../../../backend/src/test/java/com/tripee/backend/admin/AdminCityRepositoryPostgresTest.java) | 2026-12-16 | 4건 통과 |
| [JpaSourcePostgresTest](../../../backend/src/test/java/com/tripee/backend/admin/JpaSourcePostgresTest.java)                     | 2026-12-16 | 1건 통과 |
| [AuditRepositoryPostgresTest](../../../backend/src/test/java/com/tripee/backend/admin/AuditRepositoryPostgresTest.java)         | 2026-12-16 | 6건 통과 |

### 재현 절차

JDK 21 및 Gradle 의존성 캐시가 준비된 환경에서 저장소 루트를 기준으로 다음 명령을 실행한다. 격리 PostgreSQL 검증에는 Docker가 필요하다. 선택 실행은 HTTP 응답 수집 파일을 초기화하므로 계약 검사 전 전체 통합 검사를 다시 실행한다.

```sh
cd backend
./gradlew postgresContainerTest --tests '*AdminCityRepositoryPostgresTest' --offline --rerun-tasks
./gradlew postgresContainerTest --tests '*JpaSourcePostgresTest' --offline --rerun-tasks
./gradlew postgresContainerTest --tests '*AuditRepositoryPostgresTest' --offline --rerun-tasks
```

## 7. 후속 검증 계획

같은 필터와 정렬을 유지해 첫 페이지와 깊은 페이지의 응답 시간·읽은 블록 수를 비교한다. 비교용 OFFSET 쿼리는 같은 결과 집합으로 맞춘다.
