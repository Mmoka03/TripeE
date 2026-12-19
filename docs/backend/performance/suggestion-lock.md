# 체험 추천 외부 호출과 도시 행 잠금 분리

[백엔드 성능 목록](README.md) · 2026-12-17 정리

**외부 호출은 검증 트랜잭션 종료 뒤 시작된다. 잠금 대기 단축 시간은 미측정이다.**

## 1. 적용 시점 및 담당 범위

- **적용 시점 및 근거** — 2026-11-23 · `choiht0904`가 작성한 API 통합 커밋 `f82ed1e` 기준. 해당 커밋은 조사 범위 내 최초 구현 시점이다.
- **처리 주체 및 대상** — 관리자가 초안의 출처를 이용해 체험 추천을 요청하면 백엔드가 초안을 확인하고 추천 제공자를 호출한다.
- **구현 위치** — [ExperienceSuggestionService.java](../../../backend/src/main/java/com/tripee/backend/service/admin/ExperienceSuggestionService.java)의 `suggest`와 [EditLockService.java](../../../backend/src/main/java/com/tripee/backend/service/admin/EditLockService.java)의 `withLease`

## 2. 추진 배경 및 문제점

외부 제공자의 지연을 예측하기 어렵다. 외부 응답을 기다리는 동안 도시 행 잠금을 유지하면 같은 도시의 다른 DB 작업도 지연될 수 있다.

## 3. 구현 내역 및 처리 절차

편집권이 유효한 동안 초안 리비전·편집 버전과 출처 존재 여부를 확인한다. 콜백이 끝나면 실행기에 제공자 호출을 제출한다.

[ExperienceSuggestionService.java](../../../backend/src/main/java/com/tripee/backend/service/admin/ExperienceSuggestionService.java#L48) 48~62행 발췌

```java
locks.withLease(cityId, actorId, token, session, () -> {
  JsonNode draft = drafts.find(cityId).orElseThrow(() ->
      new ApiException(HttpStatus.NOT_FOUND, "DRAFT_NOT_FOUND", "초안을 찾을 수 없어요."));
  if (!draft.get("revisionId").asString().equals(input.revisionId())
      || !draft.get("editVersion").asString().equals(input.editVersion())) {
    throw new ApiException(HttpStatus.CONFLICT, "DRAFT_VERSION_MISMATCH", "초안이 변경되었습니다.");
  }
  for (int i = 0; i < input.sources().size(); i++) {
    if (sources.find(Long.parseLong(input.sources().get(i).sourceDocumentId())).isEmpty())
      throw invalid("/sources/" + i + "/sourceDocumentId");
  }
  return null;
});
// The transaction and city-row lock have ended before any external AI call starts.
var future = executor.submit(() -> provider.generate(input.sources()));
```

추천 결과는 기준 리비전과 버전을 포함해 반환하며 이 호출에서 초안을 자동 저장하지 않는다. DB 행 잠금을 끝내도 관리자 편집권은 그대로다.

## 4. 시간·공간 복잡도 및 처리 비용

N은 요청 출처 수, T는 출처 본문의 전체 길이이다. 입력 검증에서 N은 1~5개, T는 유니코드 코드 포인트 기준 최대 30,000개로 제한된다.

- **시간 복잡도** — 입력 필드와 본문 전체를 확인하는 비용의 상한은 O(N + T)이다. 유효한 요청에서 출처 존재 확인을 위한 저장소 호출은 N회이다. 개별 DB 조회 시간 및 외부 제공자 응답 시간은 별도이다.
- **공간 복잡도** — 출처 목록에 O(N)의 참조 공간이 필요하며 입력 본문을 포함하면 O(N + T)이다. 외부 응답과 초안 조회 결과는 제외한다.

외부 호출을 분리하여 DB 행 잠금 유지 구간에서 제공자 대기 시간을 제외하였다. 출처 검증의 연산 차수 및 호출 수는 유지된다.

## 5. 성능 평가 및 한계

추천 응답을 기다리는 시간은 요청 지연에 포함된다. 출처 검증도 여전히 개별 조회한다. 외부 호출 순서만으로 사용자 응답 속도와 DB 처리량 개선률을 계산할 수 없다.

## 6. 검증 방법 및 결과

`returnsUnpersistedSuggestionsAndCallsProviderOutsideLease`에서 대역 제공자가 편집권 검증 콜백 밖에서 호출되고 결과가 저장되지 않음을 확인하였다. 버전이 다르거나 등록되지 않은 출처가 있으면 호출 전에 거부한다.

다음 표는 기존 Gradle XML에 기록된 테스트 클래스별 실행 결과이다. 실행일은 UTC 기준이며, 통과 건수는 클래스 전체의 테스트 수를 의미한다.

| 테스트 코드                                                                                                                     | 실행일     | 결과     |
| ------------------------------------------------------------------------------------------------------------------------------- | ---------- | -------- |
| [ExperienceSuggestionServiceTest](../../../backend/src/test/java/com/tripee/backend/admin/ExperienceSuggestionServiceTest.java) | 2026-12-16 | 9건 통과 |

### 재현 절차

JDK 21 및 Gradle 의존성 캐시가 준비된 환경에서 저장소 루트를 기준으로 다음 명령을 실행한다. 이 단위 검사는 실제 DB 대기 시간이나 외부 서비스 응답 시간을 측정하지 않는다.

```sh
cd backend
./gradlew test --tests '*ExperienceSuggestionServiceTest' --offline --rerun-tasks
```

## 7. 후속 검증 계획

대역 제공자 지연을 0·500·2,000ms로 설정하고 격리 PostgreSQL에서 같은 도시의 두 번째 연결로 행 잠금을 요청한다. 외부 지연과 DB 대기, HTTP 총시간을 각각 기록한다.
