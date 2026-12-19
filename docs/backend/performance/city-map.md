# 공개 지도 목록의 요약 필드 조회

[백엔드 성능 목록](README.md) · 2026-12-17 정리

**지도 101개 조회 시 p50 1.78ms, p95 2.17ms였다.**

## 1. 적용 시점 및 담당 범위

- **적용 시점 및 근거** — 2026-11-23 · `choiht0904`가 작성한 API 통합 커밋 `f82ed1e` 기준. 해당 커밋은 조사 범위 내 최초 구현 시점이다.
- **처리 주체 및 대상** — 공개 지도에서 `GET /api/v1/cities`를 호출하면 도시 저장소가 표시 가능한 핀 전체를 읽는다.
- **구현 위치** — [QuerydslCityListRepository.java](../../../backend/src/main/java/com/tripee/backend/repository/city/querydsl/QuerydslCityListRepository.java)의 `list(countryCode)`

## 2. 추진 배경 및 문제점

지도 핀에는 이름·좌표·국가와 표시 상태가 필요하다. 각 도시의 본문이나 사진까지 읽으면 도시 수에 따라 사용하지 않는 데이터도 함께 증가한다.

## 3. 구현 내역 및 처리 절차

도시와 국가를 조인하고 게시 리비전을 우선 선택한다. 게시본이 없을 때만 초안을 참조한다. 공개·준비 중 상태와 필수 필드를 확인하고 선택된 열 10개를 CitySummary로 변환한다. 국가 필터도 DB에서 적용한다.

[QuerydslCityListRepository.java](../../../backend/src/main/java/com/tripee/backend/repository/city/querydsl/QuerydslCityListRepository.java#L29) 29~38행 발췌

```java
return queries.select(c.id, c.visibility, k.id, k.code, k.nameKo, k.nameEn,
        r.nameKo, r.nameEn, r.latitude, r.longitude)
    .from(c).join(k).on(k.id.eq(c.countryId))
    .join(r).on(r.id.eq(c.publishedRevisionId.coalesce(c.draftRevisionId)))
    .where(c.visibility.in("PUBLIC", "PREPARING"), countryCode == null ? null : k.code.eq(countryCode),
        r.nameKo.isNotNull(), r.nameEn.isNotNull(), r.latitude.isNotNull(), r.longitude.isNotNull())
    .orderBy(c.id.asc()).fetch().stream().map(row -> new CitySummary(row.get(c.id).toString(),
        new CitySummary.Country(row.get(k.id).toString(), row.get(k.code), row.get(k.nameKo), row.get(k.nameEn)),
        row.get(r.nameKo), row.get(r.nameEn), new CitySummary.Coordinates(row.get(r.latitude), row.get(r.longitude)),
        CityVisibility.valueOf(row.get(c.visibility)))).toList();
```

스칼라 값을 읽어 같은 트랜잭션의 JDBC 변경 뒤 오래된 엔티티를 재사용하지 않는다. 지도 계약은 전체 핀을 요구하므로 페이지 단위로 자르지 않는다.

## 4. 시간·공간 복잡도 및 처리 비용

N은 반환 도시 수, B는 응답 본문의 총바이트 수이다.

- **시간 복잡도** — 조회 결과 N건을 요약 객체로 변환하고 JSON으로 직렬화하는 비용은 O(N + B)이다.
- **공간 복잡도** — 조회 행과 요약 객체를 목록으로 보유한다. 필드 길이가 일정한 경우 O(N)이며, 응답 전체를 별도 버퍼에 저장하는 경우 O(B)가 추가된다.

요약 필드 선택은 도시당 처리량을 제한한다. 전체 지도 조회에서는 도시 수 증가에 비례하여 반환량이 증가한다. DB 조인 및 정렬은 위 산정 범위에서 제외한다.

## 5. 성능 평가 및 한계

별도 동시 작업 10개로 총 100회 실행했을 때 p50 4.39ms, p95 7.73ms, 최대 8.62ms, 오류 0건이었다. 등록 전후 응답 크기는 1개 246바이트에서 101개 21,605바이트로 증가하였다. 데이터 양을 바꾼 실험이므로 요약 조회의 개선률은 계산할 수 없다.

## 6. 검증 방법 및 결과

로컬 Docker PostgreSQL과 백엔드(포트 8080)를 사용하였다. 준비 중 도시 100개를 등록한 후 요청별로 3회 예비 실행하고 20회 순차 측정하였다. 측정 범위에는 HTTP 본문 수신과 JSON 파싱이 포함된다. p50은 중앙값, p95는 95백분위수이다. [조회 API 측정 기록](city-api-baseline.md)에 측정 조건을 명시하였다. 하단 Gradle 명령의 실행 범위는 기능 검증으로 한정된다.

국가 필터 없이 호출하고 반환 도시 수를 확인하였다. 저장소 검사는 불완전한 리비전 제외와 게시 이름 우선 선택을, 컨트롤러 검사는 공개 필드만 노출되는지 확인한다.

다음 표는 기존 Gradle XML에 기록된 테스트 클래스별 실행 결과이다. 실행일은 UTC 기준이며, 통과 건수는 클래스 전체의 테스트 수를 의미한다.

| 테스트 코드                                                                                                  | 실행일     | 결과     |
| ------------------------------------------------------------------------------------------------------------ | ---------- | -------- |
| [CityListPostgresTest](../../../backend/src/test/java/com/tripee/backend/city/CityListPostgresTest.java)     | 2026-12-16 | 2건 통과 |
| [CityListControllerTest](../../../backend/src/test/java/com/tripee/backend/city/CityListControllerTest.java) | 2026-12-16 | 6건 통과 |

### 재현 절차

JDK 21 및 Gradle 의존성 캐시가 준비된 환경에서 저장소 루트를 기준으로 다음 명령을 실행한다. 격리 PostgreSQL 검증에는 Docker가 필요하다. 선택 실행은 HTTP 응답 수집 파일을 초기화하므로 계약 검사 전 전체 통합 검사를 다시 실행한다.

```sh
cd backend
./gradlew postgresContainerTest --tests '*CityListPostgresTest' --offline --rerun-tasks
./gradlew test --tests '*CityListControllerTest' --offline --rerun-tasks
```

## 7. 후속 검증 계획

같은 도시 집합을 대상으로 요약 필드와 전체 리비전을 조회해 DB 전송량, 애플리케이션 메모리, p95를 비교한다. 동시 요청 실험과 순차 요청 실험은 분리한다.
