# 게시·삭제 후 세션 편집권 정리

[백엔드 성능 목록](README.md) · 2026-12-17 정리

**종료한 도시 1건당 로그아웃 반복 1회와 저장소 호출 2개를 피한다.**

## 1. 적용 시점 및 담당 범위

- **적용 시점 및 근거** — 2026-12-16 · 관리자 보완 작업 기록 기준. 해당 변경의 개별 커밋 작성자는 확인되지 않았다.
- **처리 주체 및 대상** — 관리자의 게시·삭제 트랜잭션과 로그아웃 시점에 편집권 서비스가 세션을 정리한다.
- **구현 위치** — [DraftService.java](../../../backend/src/main/java/com/tripee/backend/service/admin/DraftService.java), [AdminCityService.java](../../../backend/src/main/java/com/tripee/backend/service/admin/AdminCityService.java), [EditLockService.java](../../../backend/src/main/java/com/tripee/backend/service/admin/EditLockService.java)

## 2. 추진 배경 및 문제점

게시·도시 삭제로 DB 편집권이 사라져도 세션에는 도시와 토큰의 연결이 남았다. 로그아웃의 `releaseSession`은 남은 도시마다 행 잠금과 토큰 조건부 삭제를 시도한다.

## 3. 구현 내역 및 처리 절차

게시와 삭제 경로에 `locks.forgetAfterCommit(..., session)` 호출을 추가하였다. 정리 대상은 호출 때의 연결이다. 커밋 후 세션을 동기화하고 키와 값이 모두 일치할 때만 제거한다.

[EditLockService.java](../../../backend/src/main/java/com/tripee/backend/service/admin/EditLockService.java#L103) 103~115행 발췌

```java
void forgetAfterCommit(long cityId, HttpSession session) {
  var active = bindings(session);
  var original = active.get(cityId);
  TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
    @Override
    public void afterCommit() {
      synchronized (session) {
        // 외부 트랜잭션이 끝나기 전에 다시 획득한 편집권은 유지한다.
        active.remove(cityId, original);
      }
    }
  });
}
```

기존 로그아웃 처리 절차를 유지하면서 반복 처리 대상 수를 축소하였다.

[EditLockService.java](../../../backend/src/main/java/com/tripee/backend/service/admin/EditLockService.java#L117) 117~127행 발췌

```java
public void releaseSession(HttpSession session) {
  synchronized (session) {
    var snapshot = new HashMap<>(bindings(session));
    transactions.executeWithoutResult(status -> snapshot.entrySet().stream()
        .sorted(Map.Entry.comparingByKey()).forEach(entry -> {
          locks.lockCityIfPresent(entry.getKey());
          locks.deleteIfTokenMatches(entry.getKey(), entry.getValue().hash());
        }));
    bindings(session).clear();
  }
}
```

## 4. 시간·공간 복잡도 및 처리 비용

A는 로그아웃 시 유지 중인 연결 수, R은 이미 종료되었으나 이전 구현에서 세션에 잔류하던 연결 수이다.

| 로그아웃 처리                   | 변경 전               | 변경 후    |
| ------------------------------- | --------------------- | ---------- |
| 복사 및 정렬 대상 수            | A + R                 | A          |
| 도시 ID 정렬 시간 상한          | O((A + R) log(A + R)) | O(A log A) |
| 스냅샷 및 정렬용 보조 공간      | O(A + R)              | O(A)       |
| 정상 완료 시 저장소 메서드 호출 | 2(A + R)회            | 2A회       |

커밋 시 해시 맵에서 동일한 연결을 조건부 삭제하는 연산은 건당 평균 O(1)이다. 위 표는 일반적인 해시 맵 용량을 가정한다. 삭제 후에도 내부 배열의 용량은 유지될 수 있으므로 세션의 실제 힙 사용량 감소율은 별도 측정이 필요하다.

## 5. 성능 평가 및 한계

예를 들어 A와 B를 편집하다 A를 삭제하면 두 연결 중 B만 남는다. 반복 대상은 2 → 1건이고 `lockCityIfPresent`와 `deleteIfTokenMatches` 호출 합계는 4 → 2회다. 이는 코드로 계산한 예이며 실제 SQL 횟수·로그아웃 시간은 측정하지 않았다.

## 6. 검증 방법 및 결과

일반 게시와 도시 삭제 뒤 연결이 남는 실패 2건을 먼저 확인하였다. 삭제를 외부 트랜잭션에서 롤백하고 기존 토큰으로 heartbeat가 되는지 확인하였다. 커밋 시 해당 도시만 사라지고 다른 도시를 계속 편집할 수 있어야 한다. 게시 후 세션 정리와 커밋 전 재획득한 연결 보존도 검사하였다.

다음 표는 기존 Gradle XML에 기록된 테스트 클래스별 실행 결과이다. 실행일은 UTC 기준이며, 통과 건수는 클래스 전체의 테스트 수를 의미한다.

| 테스트 코드                                                                                                                     | 실행일     | 결과     |
| ------------------------------------------------------------------------------------------------------------------------------- | ---------- | -------- |
| [EditLockConcurrencyPostgresTest](../../../backend/src/test/java/com/tripee/backend/admin/EditLockConcurrencyPostgresTest.java) | 2026-12-16 | 3건 통과 |
| [DraftWorkflowPostgresTest](../../../backend/src/test/java/com/tripee/backend/admin/DraftWorkflowPostgresTest.java)             | 2026-12-16 | 1건 통과 |

### 재현 절차

JDK 21 및 Gradle 의존성 캐시가 준비된 환경에서 저장소 루트를 기준으로 다음 명령을 실행한다. 격리 PostgreSQL 검증에는 Docker가 필요하다. 선택 실행은 HTTP 응답 수집 파일을 초기화하므로 계약 검사 전 전체 통합 검사를 다시 실행한다.

```sh
cd backend
./gradlew postgresContainerTest --tests '*EditLockConcurrencyPostgresTest' --offline --rerun-tasks
./gradlew postgresContainerTest --tests '*DraftWorkflowPostgresTest' --offline --rerun-tasks
```

## 7. 후속 검증 계획

활성 편집권 수를 고정하고 이미 끝난 도시를 0·10·100개로 바꿔 로그아웃 SQL 횟수와 p95를 비교한다.
