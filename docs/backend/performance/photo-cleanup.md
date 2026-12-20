# 사진 삭제 대기열의 재시도 분리

[백엔드 성능 목록](README.md) · 2026-12-17 정리

**앞의 100건이 실패해도 두 번째 실행에서 101번째 파일이 삭제되었다.**

## 1. 적용 시점 및 담당 범위

- **적용 시점 및 근거** — 2026-12-16 · 관리자 보완 작업 기록 기준. 해당 변경의 개별 커밋 작성자는 확인되지 않았다.
- **처리 주체 및 대상** — 사진 정리 작업이 DB에 남은 삭제 요청과 파일 시스템을 처리한다.
- **구현 위치** — [PhotoCleanupService.java](../../../backend/src/main/java/com/tripee/backend/service/admin/PhotoCleanupService.java), [JpaPhotoCleanupRepository.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/jpa/JpaPhotoCleanupRepository.java), [PhotoCleanupJobJpaRepository.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/jpa/PhotoCleanupJobJpaRepository.java), [PhotoCleanupJobEntity.java](../../../backend/src/main/java/com/tripee/backend/entity/admin/PhotoCleanupJobEntity.java), [schema.sql](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql), [provision-backend.sql](../../../infra/provision-backend.sql)

## 2. 추진 배경 및 문제점

기존 pending 쿼리는 사용 중인 파일을 빼고 생성 순으로 100건을 읽었다. 선행 100건이 반복적으로 실패하면 동일한 작업이 재선택되어 101번째 정상 파일의 처리가 지연되었다.

## 3. 구현 내역 및 처리 절차

신규 스키마와 기존 DB용 프로비저닝 SQL에 실패 횟수와 다음 시각을 추가하였다. 기존 DB는 [provision-backend.sql](../../../infra/provision-backend.sql)으로 열과 갱신 권한을 먼저 적용해야 한다.

[schema.sql](https://github.com/Mmoka03/TripeE/blob/9c80b7166e986c4ea7e15f7c2207eee5318e1bd0/backend/db/schema.sql#L8) 8~14행 발췌(주석 생략)

```sql
CREATE TABLE photo_cleanup_job (
    storage_key varchar(512) PRIMARY KEY,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    failure_count integer NOT NULL DEFAULT 0 CHECK (failure_count >= 0),
    next_attempt_at timestamptz DEFAULT CURRENT_TIMESTAMP
);
```

`cleanup`은 삭제 성공 시 대기 행을 지우고 일시적인 실패는 `failed(key, true)`로 넘긴다. 재시도 간격은 실패 전 횟수에 따라 1·2·4·8·16·32·64분이다. 8번째 실패 또는 허용되지 않는 경로는 다음 시각을 NULL로 두어 자동 선택에서 빼고 행은 보존한다.

[PhotoCleanupJobJpaRepository.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/jpa/PhotoCleanupJobJpaRepository.java#L14) 14~20행 발췌

```java
@Query("""
    select j.storageKey from PhotoCleanupJobEntity j
    where j.nextAttemptAt <= CURRENT_TIMESTAMP
      and not exists (select 1 from PhotoAssetEntity a where a.storageKey = j.storageKey)
    order by j.nextAttemptAt, j.createdAt, j.storageKey
    """)
List<String> pending(Pageable page);
```

[PhotoCleanupJobJpaRepository.java](../../../backend/src/main/java/com/tripee/backend/repository/admin/jpa/PhotoCleanupJobJpaRepository.java#L28) 28~36행 발췌

```java
@Query(value = """
    UPDATE photo_cleanup_job
    SET failure_count = failure_count + 1,
        next_attempt_at = CASE WHEN :retryable AND failure_count < 7
          THEN CURRENT_TIMESTAMP + interval '1 minute' * (1 << failure_count)
          ELSE NULL END
    WHERE storage_key = :key AND next_attempt_at <= CURRENT_TIMESTAMP
    """, nativeQuery = true)
int recordFailure(@Param("key") String key, @Param("retryable") boolean retryable);
```

## 4. 시간·공간 복잡도 및 처리 비용

B는 일괄적으로 선택한 작업 수로 최대 100건이다. Q는 대기열 전체 행 수이다.

- **시간 복잡도** — 작업별 파일 처리와 DB 갱신을 각각 한 단위로 계산하면 애플리케이션의 배치 순회는 변경 전후 모두 O(B)이다. 재시도 시각 산출은 건당 O(1)이다. 실제 파일 시스템 대기 시간은 별도이다.
- **공간 복잡도** — 조회한 키 목록은 O(B)이다. 키 길이를 고정하면 실패 횟수와 다음 시각을 저장하는 추가 DB 공간은 행당 O(1), 전체 O(Q)이다.

개선 효과는 실패 항목의 연속 재선택을 방지하는 데 있다. 100건 제한은 반환 건수에 적용된다. DB의 실행 대상 선별, 참조 확인 및 정렬 비용은 Q와 실행 계획에 따라 달라진다.

## 5. 성능 평가 및 한계

첫 실행 후 실패한 100건은 미래 시각으로 밀리고 즉시 선택할 수 있는 대상은 정상 파일 1건이었다. 배치 상한은 100건으로 같다. 처리량이나 파일별 삭제 시간은 미측정이다. 실패 정보를 쓰는 UPDATE 비용이 추가된다.

## 6. 검증 방법 및 결과

기존 구조에서 대기열 지연과 누락 열 등 3건이 실패하였다. `hundredFailuresDoNotBlockLaterFileAndRetriesAreDeferred`는 DB에 101건을 만들고 임시 경로에서 처음 100건의 삭제 실패를 유도한다. 정리 작업을 두 번 호출해 마지막 파일 삭제와 실패 행 보존을 검사하였다. 실패 횟수 7을 주입해 8회째 보류도 검사하였다. 별도 격리 DB에서 이전 스키마에 프로비저닝을 두 번 적용해 기존 행과 권한을 확인하였다. 실제 기존 검수 DB에는 적용하지 않았다.

다음 표는 기존 Gradle XML에 기록된 테스트 클래스별 실행 결과이다. 실행일은 UTC 기준이며, 통과 건수는 클래스 전체의 테스트 수를 의미한다.

| 테스트 코드                                                                                                                         | 실행일     | 결과     |
| ----------------------------------------------------------------------------------------------------------------------------------- | ---------- | -------- |
| [PhotoRepositoryPostgresTest](../../../backend/src/test/java/com/tripee/backend/admin/PhotoRepositoryPostgresTest.java)             | 2026-12-16 | 5건 통과 |
| [PhotoCleanupProvisioningPostgresTest](../../../backend/src/test/java/com/tripee/backend/PhotoCleanupProvisioningPostgresTest.java) | 2026-12-16 | 1건 통과 |

### 재현 절차

JDK 21 및 Gradle 의존성 캐시가 준비된 환경에서 저장소 루트를 기준으로 다음 명령을 실행한다. 격리 PostgreSQL 검증에는 Docker가 필요하다. 선택 실행은 HTTP 응답 수집 파일을 초기화하므로 계약 검사 전 전체 통합 검사를 다시 실행한다.

```sh
cd backend
./gradlew postgresContainerTest --tests '*PhotoRepositoryPostgresTest' --offline --rerun-tasks
./gradlew postgresContainerTest --tests '*PhotoCleanupProvisioningPostgresTest' --offline --rerun-tasks
```

## 7. 후속 검증 계획

실패율별로 정상 파일이 대기하는 시간과 배치당 UPDATE 수를 기록한다. 자동 보류된 행은 운영자가 원인을 확인해야 한다.
