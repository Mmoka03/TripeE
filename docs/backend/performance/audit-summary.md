# 감사 이력의 목록과 상세 분리

[백엔드 성능 목록](README.md) · 2026-12-17 정리

**이력 20건을 표시할 때 목록에서 선택하는 변경 전후 JSON은 0개다.**

## 1. 적용 시점 및 담당 범위

- **적용 시점 및 근거** — 2026-11-23 · `choiht0904`가 작성한 API 통합 커밋 `f82ed1e` 기준. 해당 커밋은 조사 범위 내 최초 구현 시점이다.
- **처리 주체 및 대상** — 감사 이력을 확인하는 관리자가 목록을 열고 특정 사건의 상세 내용을 요청한다.
- **구현 위치** — [QuerydslAuditRepository.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/querydsl/QuerydslAuditRepository.java)의 `list`, `summary`, `find`와 [AuditService.java](../../../backend/src/main/java/com/tripee/backend/service/admin/AuditService.java)

## 2. 추진 배경 및 문제점

게시 전후 본문과 근거를 담은 JSON은 사건마다 크기가 다르다. 목록에 전부 포함하면 열어 보지 않는 상세 데이터까지 DB에서 애플리케이션으로 전송하게 된다.

## 3. 구현 내역 및 처리 절차

상세는 변경 전후 두 열을 선택한다.

[QuerydslAuditRepository.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/querydsl/QuerydslAuditRepository.java#L35) 35~39행 발췌

```java
public Optional<JsonNode> find(long id) {
  var row = queries.select(E.id, E.cityRefId, E.revisionRefId, E.safetyRevisionRefId, A.id, A.displayName,
          E.action, E.occurredAt, E.snapshotSchemaVersion, E.beforeData, E.afterData)
      .from(E).join(A).on(A.id.eq(E.actorId)).where(E.id.eq(id)).fetchOne();
  if (row == null) return Optional.empty();
```

목록은 필요한 요약 필드만 지정해 조회하고 도시와 이전 ID로 제한한다.

[QuerydslAuditRepository.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/querydsl/QuerydslAuditRepository.java#L48) 48~55행 발췌

```java
public List<JsonNode> list(Long cityId, Long before, int limit) {
  // 목록에서는 큰 JSON 스냅샷을 읽지 않음.
  return queries.select(E.id, E.cityRefId, E.revisionRefId, E.safetyRevisionRefId, A.id, A.displayName,
          E.action, E.occurredAt)
      .from(E).join(A).on(A.id.eq(E.actorId))
      .where(cityId == null ? null : E.cityRefId.eq(cityId), before == null ? null : E.id.lt(before))
      .orderBy(E.id.desc()).limit(limit).fetch().stream().<JsonNode>map(this::summary).toList();
}
```

DB에서 조회한 뒤 응답 직전에 필드를 지우는 방식과 달리 SELECT 단계에서 큰 필드를 제외한다.

## 4. 시간·공간 복잡도 및 처리 비용

한 페이지의 사건 수를 L, 사건당 요약 정보 크기를 S, 해당 페이지에 포함될 변경 전후 JSON의 총크기를 J로 정의한다.

| 처리 범위                     | 전체 필드 조회 가정 | 현재 요약 조회 |
| ----------------------------- | ------------------- | -------------- |
| 결과 직렬화 시간              | O(L × S + J)        | O(L × S)       |
| 결과를 메모리에 유지하는 공간 | O(L × S + J)        | O(L × S)       |

요약 필드 크기가 일정하면 두 비용 모두 L에 비례한다. 개별 상세 조회에는 해당 사건의 JSON 크기에 비례하는 비용이 발생한다. DB의 필터링 및 정렬 비용은 별도로 산정한다.

## 5. 성능 평가 및 한계

상세와 같은 필드를 모두 읽는 가정과 비교하면 최대 40개 JSON 값을 목록에서 제외한다. 이는 쿼리 구조상 차이다. 과거 전체 조회 구현이나 전송 바이트·응답 시간의 비교값은 없다.

## 6. 검증 방법 및 결과

도시 필터·페이지 경계·NULL 참조·JSON 타입을 검증하고, 도시 삭제 후에도 개별 이력의 스냅샷을 읽을 수 있는지 확인하였다. 컨트롤러 테스트는 상세와 과거 게시본의 응답 구조를 검사한다.

다음 표는 기존 Gradle XML에 기록된 테스트 클래스별 실행 결과이다. 실행일은 UTC 기준이며, 통과 건수는 클래스 전체의 테스트 수를 의미한다.

| 테스트 코드                                                                                                             | 실행일     | 결과     |
| ----------------------------------------------------------------------------------------------------------------------- | ---------- | -------- |
| [AuditRepositoryPostgresTest](../../../backend/src/test/java/com/tripee/backend/admin/AuditRepositoryPostgresTest.java) | 2026-12-16 | 6건 통과 |
| [AuditControllerTest](../../../backend/src/test/java/com/tripee/backend/admin/AuditControllerTest.java)                 | 2026-12-16 | 5건 통과 |

### 재현 절차

JDK 21 및 Gradle 의존성 캐시가 준비된 환경에서 저장소 루트를 기준으로 다음 명령을 실행한다. 격리 PostgreSQL 검증에는 Docker가 필요하다. 선택 실행은 HTTP 응답 수집 파일을 초기화하므로 계약 검사 전 전체 통합 검사를 다시 실행한다.

```sh
cd backend
./gradlew postgresContainerTest --tests '*AuditRepositoryPostgresTest' --offline --rerun-tasks
./gradlew test --tests '*AuditControllerTest' --offline --rerun-tasks
```

## 7. 후속 검증 계획

같은 사건 20개로 요약 투영과 전체 투영을 반복 비교한다. 변경 전후 JSON을 1KB·100KB로 바꿔 DB에서 읽은 바이트와 HTTP 응답 크기, p95를 각각 기록한다.
