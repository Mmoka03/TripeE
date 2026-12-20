# 관리자 백엔드 리팩토링 및 최적화 검토

> 이전 검토 기록이다. 현재 리팩토링의 범위와 우선순위는 [코드 재사용성 및 가독성 검토](2026-12-17-admin-maintainability.md)를 따른다.

2026-12-17 · `codex/feature-admin-improvements` 작업 트리 · [성능 측정 결과와 재현 코드](../../backend/performance/draft-item-count-baseline.md)

**첫 작업은 초안 저장 후 동일한 상세 데이터를 다시 조회하는 코드의 제거를 권고한다.** 모든 입력 규모에서 확인되었고 변경 범위가 작다. 대량 저장의 가장 큰 SQL 증가 요인은 사진과 콘텐츠의 항목별 처리이다. 아래 항목은 검토 결과이며 제품 코드에 적용하지 않았다.

## 1. 권장 순서

| 순서 | 대상                         | 확인 근거                                          | 권고 사항                                               |
| ---- | ---------------------------- | -------------------------------------------------- | ------------------------------------------------------- |
| R1   | 초안 상세 중복 조회          | 모든 측정 조건에서 저장당 3회                      | 감사 기록용으로 조회한 변경 후 객체를 응답에도 사용     |
| R2   | 사진·태그 연결 교체          | 사진 100건에서 검증 100회와 삽입 100회             | 소속·유효성 일괄 검증 후 집합 단위 삽입                 |
| R3   | 기존 콘텐츠 대조와 쓰기      | 콘텐츠 100건에서 UPDATE와 DELETE 합계 200회        | ID별 맵 구성과 변경 없는 항목의 쓰기 생략을 단계별 적용 |
| R4   | 요청 검증과 편집권 시간 규칙 | 코드 중복 확인                                     | 공통 형식 검증과 업무별 오류 처리를 분리                |
| R5   | 게시본 복사 및 추천 요청     | 반복 질의 또는 과도한 조회를 코드로 확인           | 사용 빈도와 처리 시간을 측정한 후 적용 범위 결정        |
| R6   | 관리자 통합 테스트           | 하나의 테스트 메서드에 여러 업무 시나리오가 연결됨 | 독립 회귀 검사와 전체 흐름 검사를 병행                  |

R1~R3은 기존 테이블로 구현할 수 있다. 개별 SQL 호출 감소량으로 응답 시간 개선율을 추정하지 않는다. R4~R6은 변경 용이성과 추가 측정 필요성을 기준으로 분류하였다.

## 2. 초안 저장 경로

### R1. 변경 후 상세 조회 결과 재사용

[DraftRepository](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftRepository.java#L113)는 감사 이벤트의 `after_data`를 작성하기 위해 변경 후 초안을 조회한다. [DraftService](../../../backend/src/main/java/com/tripee/backend/service/admin/DraftService.java#L150)는 저장소 호출 직후 같은 초안을 조회하여 응답 및 ETag를 생성한다. [상세 SQL](../../../backend/src/main/resources/sql/draft-detail.sql)은 사진, 출처, 안전정보까지 JSON으로 집계한다.

저장소의 `replace`가 감사에 사용한 변경 후 객체를 반환하도록 조정하고 서비스가 해당 객체로 ETag를 생성한다. 변경 전 검증용 조회와 감사 기록은 유지한다. 동일한 구조가 있는 `create`와 `reviewSafety`는 경로별로 확인 후 적용한다. 이번 실측 대상은 `replace`이다.

**완료 조건** — 재저장 시 상세 SQL 3회에서 2회로 감소, 반환 본문과 감사 스냅샷 일치, 후속 GET과 ETag 일치, 감사 INSERT 실패 시 전체 롤백. 트랜잭션 밖의 캐시를 추가할 필요가 없다.

### R2. 사진·태그 유효성 검사 및 삽입 일괄 처리

[DraftContentStore](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftContentStore.java#L22)는 사진 한 건마다 도시 소속을 확인하고 기존 연결 삭제 후 개별 삽입한다. 사진 100건 조건에서 저장 중앙값은 29.70ms이며 전체 211회 중 200회가 해당 경로였다. 태그는 1건만 측정하였다.

[출처 일괄 처리](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftSourceStore.java#L24)처럼 유효한 ID 집합을 조회하고 요청 배열 순서대로 누락된 첫 위치를 결정한다. 연결 삽입은 한 문장으로 처리한다. 사진과 태그는 검증 조건이 다르므로 각 조건은 분리한다.

**완료 조건** — 사진 1·10·100건에서 소속 검증과 연결 삽입을 각각 1회로 제한한다. 기존 연결 삭제는 별도 집계한다. 타 도시 사진의 오류 경로, 기존 비활성 태그 유지와 신규 연결 거절, 순서 교환, 빈 배열로 연결 해제, 실패 시 기존 상태 보존을 확인한다. 사진 원본은 삭제하지 않는다.

### R3. 콘텐츠 ID 매핑과 변경 여부 판정

[기존 항목 확인](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftContentStore.java#L39)과 [변경 전 데이터 검색](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftContentStore.java#L75)은 각각 목록 검색을 반복한다. 기존 100건을 그대로 저장하면 후자의 반복문에서만 ID를 10,000회 대조한다. 해당 조건의 저장 중앙값 26.75ms에는 PostgreSQL 처리 시간도 포함되므로 Java 반복문의 기여도는 별도로 측정해야 한다.

1. 변경 전 초안을 ID별로 색인하여 항목 검색과 소속 검증에 사용한다. 모든 기존 항목이 초안 상세에 포함되는지 확인한 후 기존 ID 조회 SQL의 제거 여부를 결정한다.
2. 제목·본문·종류뿐 아니라 순서와 선정 여부를 포함하여 실제 변경 여부를 판정한다. 기존 `unchanged`는 출처 확인 기록 승계용이므로 전체 수정 생략 조건으로 사용할 수 없다.
3. 출처가 이전과 현재 모두 비어 있으면 연결 DELETE 생략을 검토한다. 출처가 있는 경우 명시적 `CONFIRM`에 따른 확인자와 시각 갱신을 보존한다.

**완료 조건** — 동일 입력, 순서만 변경, 선정 여부만 변경, 출처 추가·삭제·재확인, 잘못된 콘텐츠 ID를 각각 테스트한다. 항목별 쓰기를 줄여도 성공 시 초안 버전 증가와 감사 기록 생성 규칙은 유지한다.

## 3. 유지보수 및 후속 측정

### R4. 오류 계약과 시간 규칙의 중복 제거

- **조건부 요청** — [도시 노출 변경·삭제](../../../backend/src/main/java/com/tripee/backend/service/admin/AdminCityService.java#L54), [초안](../../../backend/src/main/java/com/tripee/backend/service/admin/DraftService.java#L186), [안전정보](../../../backend/src/main/java/com/tripee/backend/service/admin/SafetyService.java#L53)의 네 곳에 동일한 If-Match 누락·형식 검사가 있다. 공통 검사는 428과 400을 처리하고 버전 불일치의 412 오류 코드는 각 도메인에서 유지한다. 검증 순서 변경으로 편집권 오류가 다른 응답으로 바뀌지 않도록 한다.
- **ID 변환** — 관리자 컨트롤러와 서비스에서 양의 정수 형식과 bigint 범위를 반복 검사한다. 값 변환만 공유하고 경로·쿼리·본문별 오류 코드와 JSON Pointer는 호출자가 결정한다. 0이 유효한 편집 버전은 별도로 처리한다.
- **편집권** — [서비스](../../../backend/src/main/java/com/tripee/backend/service/admin/EditLockService.java#L65)의 응답·갱신 계산과 [저장소](../../../backend/src/main/java/com/tripee/backend/repository/admin/EditLockRepository.java#L59)의 만료 계산에서 300초가 반복된다. 서버에서 한 번 계산한 만료 시각을 저장과 응답에 공유하고 [DB의 5분 제약](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L292) 및 API의 60초 갱신 주기와 일치하는지 검사한다.

### R5. 추가 측정 후 판단할 조회 경로

- [게시본 복사](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftRepository.java#L66)는 콘텐츠마다 본문 복사와 출처 복사를 실행한다. 새 ID와 기존 ID의 대응, 확인 기록 보존, 폐기 후 버전 번호 재사용 방지가 필요하다. 재저장과 별도로 최초 복사 시간을 측정한다.
- [체험 추천](../../../backend/src/main/java/com/tripee/backend/service/admin/ExperienceSuggestionService.java#L48)은 버전 두 개를 확인하기 위해 전체 초안을 읽고 개별 출처를 조회한다. 버전 전용 조회를 우선 검토한다. 출처는 최대 5건이며 외부 호출은 이미 잠금 종료 후 실행한다. 추천 기능의 실제 호출 빈도와 DB 점유 시간을 확인한 후 우선순위를 결정한다.

### R6. 통합 테스트의 실패 원인 분리

[DraftWorkflowPostgresTest](../../../backend/src/test/java/com/tripee/backend/admin/DraftWorkflowPostgresTest.java#L65)의 단일 메서드에서 도시 생성부터 안전 충돌, 사진 등록, 게시, 삭제까지 이어진다. 앞 단계 실패 시 후속 단계의 검증이 생략된다. 전체 정상 흐름 한 건을 유지하고 실패·롤백 검사를 독립된 초기 데이터로 분리한다. [AdminWriteGuardsPostgresTest](../../../backend/src/test/java/com/tripee/backend/admin/AdminWriteGuardsPostgresTest.java)의 기존 검사와 중복을 제거하고 필수 HTTP 응답 조합의 누락 여부를 확인한다.

## 4. 검증 및 적용 기준

이번 검토에서는 임시 격리 테스트만 실행하였다. 제품 코드, 기존 검수 DB, 프론트엔드 및 정규 테스트 코드는 변경하지 않았다. 후속 작업은 R1부터 각 항목의 SQL 횟수와 동작 보존 테스트를 먼저 작성하고 실패를 확인한 뒤 적용한다. 변경 후에는 [작업 계획의 전체 검사](../../../tools/admin-review/README.md#자동-검사)와 동일 조건의 재측정을 수행한다.
