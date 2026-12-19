# 사진 업로드의 디코딩 전 검사와 잠금 범위

[백엔드 성능 목록](README.md) · 2026-12-17 정리

**10MiB 초과 파일은 전체 읽기 전에, 4천만 픽셀 초과 이미지는 디코딩 전에 거절한다.**

## 1. 적용 시점 및 담당 범위

- **적용 시점 및 근거** — 2026-11-23 · `choiht0904`가 작성한 API 통합 커밋 `f82ed1e` 기준. 해당 커밋은 조사 범위 내 최초 구현 시점이다.
- **처리 주체 및 대상** — 관리자 사진 업로드 시 백엔드가 이미지와 사용 권한을 검사하고 파일과 DB 메타데이터를 저장한다.
- **구현 위치** — [PhotoService.java](../../../backend/src/main/java/com/tripee/backend/service/admin/PhotoService.java)의 `upload`와 [EditLockService.java](../../../backend/src/main/java/com/tripee/backend/service/admin/EditLockService.java)의 `withLease`

## 2. 추진 배경 및 문제점

큰 이미지를 디코딩하는 동안 DB 행 잠금을 점유하면 같은 도시를 다루는 요청이 기다릴 수 있다. 압축된 파일 크기만으로 디코딩 메모리를 예측하기도 어렵다.

## 3. 구현 내역 및 처리 절차

편집권을 확인한 뒤 첫 잠금 구간을 끝낸다. 파일 크기를 먼저 확인하고 헤더에서 가로와 세로를 읽어 픽셀 상한을 검사한 후 디코딩한다.

[PhotoService.java](../../../backend/src/main/java/com/tripee/backend/service/admin/PhotoService.java#L58) 58~63행 발췌

```java
int width = reader.getWidth(0);
int height = reader.getHeight(0);
if (width <= 0 || height <= 0 || (long) width * height > 40_000_000L) {
  throw ApiException.validation("/file", "사진 해상도를 확인해 주세요.");
}
var image = reader.read(0);
```

변환한 파일을 쓴 뒤 메타데이터 삽입 시 편집권을 다시 확인한다. 등록 실패 시 작성한 파일을 정리한다.

[PhotoService.java](../../../backend/src/main/java/com/tripee/backend/service/admin/PhotoService.java#L79) 79~85행 발췌

```java
Path path = storage.resolve(key);
Files.write(path, normalized, java.nio.file.StandardOpenOption.CREATE_NEW);
try {
  return locks.withLease(cityId, actorId, token, session, () -> photos.insert(cityId, key,
      metadata.get("sourceUrl").asString(), nullable(metadata.get("creatorName")),
      nullable(metadata.get("licenseName")), nullable(metadata.get("licenseUrl")),
      nullable(metadata.get("usageNote")), metadata.get("rightsConfirmed").asBoolean()));
```

## 4. 시간·공간 복잡도 및 처리 비용

F는 업로드 파일의 바이트 수, P는 가로와 세로를 곱한 픽셀 수, E는 변환한 PNG의 바이트 수이다.

- **시간 복잡도** — 입력 읽기와 출력 기록에는 O(F + E)가 소요된다. 해상도 판정은 크기 정보를 확보한 후 O(1)이다. 디코딩과 재인코딩 시간은 이미지 형식 및 압축 특성에 따라 달라진다.
- **공간 복잡도** — 픽셀당 저장 크기를 고정하면 주요 버퍼의 합은 O(F + P + E)이다. 동시 처리 건수가 U이고 각 파일 크기가 유사할 경우 주요 버퍼의 합은 O(U × (F + P + E))이다.

예를 들어 4천만 픽셀을 픽셀당 4바이트로 보관하면 픽셀 배열만 약 153MiB가 필요하다. 이는 계산 예시이며 실제 힙 측정값은 아니다. 파일 크기 제한과 픽셀 수 제한은 서로 다른 자원 사용량을 제어한다.

## 5. 성능 평가 및 한계

두 편집권 검사 사이에 변환과 파일 기록을 수행한다. 두 번의 검사 비용이 들며 정상 이미지 처리 시 전체 파일과 디코딩 메모리가 여전히 필요하다. 최대 힙 감소량과 행 잠금 대기 차이는 측정되지 않았다.

## 6. 검증 방법 및 결과

크기 경계와 초과 파일의 읽기 차단, 픽셀 제한 초과 시 디코딩 차단, 형식 불일치, DB 등록 실패 후 파일 제거를 단위 검사하였다. 실제 동시 업로드 실험은 포함되지 않았다.

다음 표는 기존 Gradle XML에 기록된 테스트 클래스별 실행 결과이다. 실행일은 UTC 기준이며, 통과 건수는 클래스 전체의 테스트 수를 의미한다.

| 테스트 코드                                                                                       | 실행일     | 결과      |
| ------------------------------------------------------------------------------------------------- | ---------- | --------- |
| [PhotoServiceTest](../../../backend/src/test/java/com/tripee/backend/admin/PhotoServiceTest.java) | 2026-12-16 | 11건 통과 |

### 재현 절차

JDK 21 및 Gradle 의존성 캐시가 준비된 환경에서 저장소 루트를 기준으로 다음 명령을 실행한다. 이 단위 검사는 실제 DB 대기 시간이나 외부 서비스 응답 시간을 측정하지 않는다.

```sh
cd backend
./gradlew test --tests '*PhotoServiceTest' --offline --rerun-tasks
```

## 7. 후속 검증 계획

같은 해상도·포맷의 파일로 동시 업로드 수만 바꾸고 최대 힙과 GC 시간, 같은 도시의 두 번째 연결이 기다리는 시간을 측정한다.
