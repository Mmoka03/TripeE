# 백엔드 실행과 테스트

JDK 21을 준비하고 저장소 루트에서 실행함. 첫 실행에는 Gradle과 의존성을 다운로드할 인터넷 연결이 필요함.

```sh
cd backend
./gradlew test
./gradlew bootRun
```

기본 포트는 8080이며 Windows에서는 `gradlew.bat`를 사용함. DB 없이 서버 기동과 관리자 CSRF 발급을 확인할 수 있음. 공개 조회 4종은 아래 `postgres` 프로필에서 실행함. 공개 목록·검색·상세·태그의 요청과 응답은 [API 계약](../docs/backend/api-v1.md)에, 관리자 화면에서 사용할 수 있는 기능은 [관리자 안내](../docs/admin-implementation-v1.md)에 정리함.

## PostgreSQL 연결

[개발 DB 실행 안내](../docs/backend/docker-development.md)에 따라 DB를 시작하고 앱 계정 `tripee_backend`를 준비함. 기존 개발 DB도 `infra/`에서 `docker compose run --rm --no-deps db-provision`을 한 번 다시 실행해 상세·태그 조회 권한을 적용함. `postgres` 프로필은 기본 스키마를 `tripee`로 지정하며 DDL 초기화는 Compose가 담당함.

Mac의 zsh에서 `backend/`로 이동한 뒤 아래 명령을 실행함. 첫 줄에서 `infra/.env`에 설정한 앱 비밀번호를 입력함. 호스트에서 실행하는 Gradle은 Compose의 환경 파일을 자동으로 읽지 않음.

```zsh
read -rs 'TRIPEE_DB_PASSWORD?앱 DB 비밀번호: ' && echo
export TRIPEE_DB_PASSWORD
./gradlew postgresTest
./gradlew bootRun --args='--spring.profiles.active=postgres'
```

기본 접속 주소는 `127.0.0.1:5433/tripee`임. DB 이름이나 매핑 포트를 바꾸었다면 같은 셸에 `POSTGRES_DB`와 `POSTGRES_HOST_PORT`를 해당 값으로 설정함. 다른 호스트는 `TRIPEE_DB_HOST`로 지정함. IDE에서도 같은 환경 변수와 활성 프로필을 사용함.

## API 개발과 테스트

관리자 API는 `postgres` 프로필에서 사용함. `GET /api/v1/admin/csrf`로 받은 세션 쿠키와
`X-CSRF-TOKEN`으로 `POST /api/v1/admin/session`에 `loginId`, `password`를 전송함.
로그인 성공 후 CSRF 토큰을 다시 받아 같은 세션의 활동 보고와 로그아웃에 사용함.
활동 보고는 `POST /api/v1/admin/session/activity`에 `{"event":"CLICK"}`처럼 전송함.
`INPUT`, `CLICK`, `NAVIGATION`을 지원하며 서버가 수신한 시각으로 한 시간 만료를 계산함.
`GET /api/v1/admin/session`은 현재 상태 조회, `DELETE /api/v1/admin/session`은 로그아웃임.

초기 관리자는 DB 관리 계정으로 `admin_account`에 등록함. `password_hash`는
Spring Security의 `BCryptPasswordEncoder.encode`로 만든 BCrypt 해시를 사용함.
계정의 `is_active`가 true일 때 로그인할 수 있음. 기존 앱 계정에는 프로비저닝 명령을
다시 실행해 로그인에 필요한 열 조회 권한을 부여함.
국가 사전은 `GET /api/v1/admin/countries`, 비활성 항목까지 포함한 태그 사전은
`GET /api/v1/admin/tags`로 조회함.

편집권은 로그인 세션과 편집 창 UUID에 연결됨. `GET /api/v1/admin/cities/{cityId}/edit-lock`으로
상태를 조회하고, `POST`에 `{"editorInstanceId":"<UUID>"}`를 전달해 획득함.
획득 응답의 `leaseToken`을 이후 `X-Edit-Lock-Token` 헤더에 전달함. 같은 경로의
`DELETE`로 반납하고, `POST /heartbeats`로 5분 유효 시간을 갱신함. 변경 요청에는
CSRF 토큰도 필요함. 앱 계정 권한을 갱신하려면 DB 안내의 프로비저닝을 다시 실행함.
편집권 획득·갱신·반납과 초안 변경·안전정보 게시는 DB 행 잠금을 얻은 뒤 세션 유효성을
다시 확인함. 잠금 대기 중 세션이 만료되거나 무효화되면 `401 SESSION_EXPIRED`를 반환함.
편집권 연결 확인은 관리자 활동으로 취급하지 않으며 한 시간 비활동 만료를 연장하지 않음.

새로고침 후 본인 편집은 `POST /api/v1/admin/cities/{cityId}/edit-lock/resumptions`로 재개함.
잠금 조회에서 확인한 `expectedEditorInstanceId`와 새 `editorInstanceId`를 전달하며 CSRF가 필요함.
같은 관리자·같은 로그인 세션의 유효한 잠금만 토큰을 교체함. 이전 창의 저장·갱신·반납은 차단함.
이미 편집 창이 바뀌었으면 409이며 다시 상태를 확인함. 미저장 입력은 복구하지 않음.

사진은 기본적으로 백엔드 실행 디렉터리의 `data/photos/`에 저장함. 다른 위치를 쓸 때는 `TRIPEE_PHOTOS_DIRECTORY`로 지정함. 공개 정적 파일 경로와 분리하고 DB 백업 시 이 디렉터리도 보존함.

- JPEG·PNG·WebP 입력은 10 MiB·4천만 화소 이하로 제한함. 원본과 권리 증빙은 관리자만 조회할 수 있음.
- 패널용(긴 변 960px)과 확대용(1920px)은 메타데이터를 제거한 JPEG로 생성함. 작은 사진은 확대하지 않음. 기존 PNG는 새 원본을 등록하기 전까지 그대로 조회함.
- 익명 요청은 현재 공개본에 연결된 권리 확인 완료·미차단 사진만 허용함. 차단 시 두 크기 모두 접근할 수 없음.
- 기존 DB에는 [앱 계정 준비 절차](../docs/backend/docker-development.md)로 004까지 적용한 뒤 서버를 시작함. 구형 업로드 요청은 출처 유형이 없어 422가 발생하므로 [사진 API](../docs/backend/api-v1.md)에 맞춘 프론트엔드와 함께 갱신함.

대표 경험 후보 API `POST /api/v1/admin/cities/{cityId}/draft/experience-suggestions`는
등록된 출처, 편집권, 초안 버전을 확인하고 공급자 응답을 검증함. AI 제공자는 아직 정해지지 않아
기본 설정에서는 `502 AI_UPSTREAM_ERROR`를 반환하며 후보를 생성하지 않음. 제공자 결정 후
`ExperienceSuggestionProvider` 구현을 Spring 빈으로 등록해야 실제 생성할 수 있음. 구현체는 입력 자료를
명령이 아닌 신뢰할 수 없는 데이터로 취급하고 외부 서비스 연결 및 취소를 안전하게 처리해야 함.
AI 호출은 DB 잠금 밖에서 최대 30초 동안 기다리며 응답은 자동으로 저장하거나 게시하지 않음.

요청 DTO에는 Jakarta Validation 제약을 적용하고 MVC 테스트로 입력·응답을 확인함. 공통 설정은 DTO에 선언되지 않은 JSON 필드를 거부함. 공개 조회와 관리자 접근 오류에는 Problem Details의 `type`, `status`, `instance`와 프로젝트 필드 `code`, `traceId`를 담음. 관리자 쓰기 API의 422 업무 검증 오류에는 `violations[{path,code,message}]`를 제공함. path는 요청 본문 기준 JSON Pointer이며 일반 초안·안전 독립 게시·재검토의 중첩 위치를 구분함. 게시 실패는 미리보기와 같은 초안/유효 안전정보 경로를 사용함. 첫 오류만 반환할 수 있으며 구문·헤더 등의 400 오류는 기존 공통 안내를 유지함.

백엔드는 하나의 애플리케이션으로 배포하고 `controller`, `service`, `repository`, `config` 계층 아래에
`admin`, `city`, `tag` 기능별 패키지를 둠. `controller`는 HTTP 요청·응답, `service`는 업무 규칙과
트랜잭션, `repository`는 DB 조회·저장을 담당함. 관리자 인증 설정은 `config/admin`, 공통 예외와
오류 응답은 `common/exception`, 공통 요청 필터는 `common/filter`, JPA 엔티티는 `entity`에 둠.
도시 검색·조회와 감사 이력은 `repository/*/querydsl`, 사진·정리 작업은
`repository/admin/jpa`에서 구현함. Querydsl Q 타입은 Gradle 컴파일 시 자동 생성함.
PostgreSQL 데이터 접근 방식과 변경 기준은 [데이터 접근 결정](../docs/backend/backend-database-access.md)을 참고함.

기능을 추가할 때는 계약에서 기대 동작 하나를 골라 실패하는 테스트를 먼저 실행하고, 통과하는 최소 구현을 작성한 뒤 리팩터링함. 예를 들어 준비 중인 도시가 지도 핀에 포함되는지는 `./gradlew test --tests '*CityVisibilityTest'`로 확인함.

- `./gradlew build`는 DB 없이 도메인 규칙, MVC 요청 처리, 서버 기동을 테스트하고 실행 JAR를 생성함.
  Windows에서 심볼릭 링크 생성 권한이 없으면 링크 경로 이탈 검사 1건만 건너뜀.
  일반 파일·상위 경로 접근 검사는 계속 실행하며, Linux CI에서는 링크 검사도 실행함.
- `./gradlew postgresTest`는 실행 중인 PostgreSQL에 앱 계정으로 접속해 기본 스키마, 도시 조회와 접근 권한을 확인함. 매번 현재 DB를 대상으로 실행함.
- `./gradlew controllerTest`는 HTTP 경로·검증·인증 경계를 검사함. 세션 테스트는 서비스와 보안 필터를 함께 사용함.
- `./gradlew serviceTest`는 DB 없이 업무 규칙을 검사함.
- `./gradlew repositoryTest`는 실행 중인 PostgreSQL의 저장소 조회와 권한을 검사함. 테스트용 임시 테이블은 트랜잭션 종료 시 롤백함.
- `postgresTest`는 저장소 테스트와 게시 상세 서비스·SQL 통합 테스트를 함께 실행함.
- `./gradlew postgresContainerTest`는 Testcontainers로 격리된 PostgreSQL을 생성하고 실제 스키마와
  제한된 앱 계정을 준비한 뒤 관리자 A/B 동시 잠금 및 도시 생성·게시·삭제 흐름을 검사함.
  Docker 실행 환경이 필요하며 개발 DB를 사용하지 않음. CI에서도 이 작업을 실행함.
- `postgresContainerTest` 실행 후 저장소 루트에서 `pnpm --dir tools/api-contract install --frozen-lockfile`과
  `pnpm --dir tools/api-contract test:integration`을 실행하면 격리 DB의 MockMvc 응답을 OpenAPI와 비교함.
  상태 코드, JSON 스키마, Content-Type, 명세 헤더와 필수 시나리오를 검사하며 CI에서도 실행함.
  테스트 결과는 `backend/build/contract/`에 임시 저장되므로 실제 데이터나 토큰을 넣지 않음.
  모든 API 조합과 실제 TCP·프론트엔드 연동을 검증하는 것은 아님.
- `python3 backend/tools/run-postgres-tests.py`는 기존 호환용 실행 경로이며 같은 목적의 독립 스크립트임.
  신규 테스트는 `postgresContainerTest`를 사용함.
- 위 테스트와 `./gradlew test`를 실행한 뒤 `./gradlew combinedContainerCoverageReport`로
  두 테스트의 커버리지를 합산할 수 있음.
- 실제 서버가 기동하면 저장소 루트에서 `pnpm --dir tools/api-contract test:live`로 HTTP 응답을 OpenAPI와 대조함. 다른 포트에서는 `TRIPEE_API_ORIGIN`에 서버 주소를 설정함. 상세 응답은 DB에 해당 상태의 도시가 있을 때 검사함.

[백엔드 성능 개선 기록](../docs/backend/performance/README.md)에서 초안 저장 최적화, 도시 조회 API 측정값, 사진 정리와 편집권 처리 내역을 확인할 수 있음.

## 안전정보 원문 점검

기존 개발 DB는 저장소 루트에서 `docker compose --env-file infra/.env -f infra/compose.yaml --profile setup run --rm db-provision`을 실행함. 기존 볼륨에 002 마이그레이션과 앱 권한이 적용됨. 새 DB는 초기화 때 동일한 SQL을 적용함.

관리자는 도시 안전정보 또는 ‘일본 전국 공지’에서 원문을 대조하고 게시함. 메모, 원문 발췌, 예외 게시 사유는 관리자 화면과 게시 이력에서 확인함. 원문이 잘못되어 정정·철회하는 경우 새 판을 게시함. 공지에 적힌 기간이 끝난 경우에는 종료 시각 이후 원문을 확인하고 ‘예정 기간 종료’로 게시해야 이력에서 종료 사유가 구분됨.

정기 점검을 켜려면 백엔드 프로세스의 `TRIPEE_SAFETY_MONITOR_URLS`에 운영자가 점검하기로 한 HTTPS 원문 URL을 쉼표로 연결해 입력함. 점검 대상은 게시된 안전정보에 실제로 연결된 URL임. 설정이 비어 있으면 외부 요청이 발생하지 않음. 서버가 실행 중일 때 한국 시각 09시·21시에 같은 URL을 한 번 읽고 바이트 단위 SHA-256을 비교함. 페이지의 날짜·배너 변화도 변경 후보가 될 수 있어 관리자가 실제 공지 내용을 대조함. 상시 바뀌는 포털 첫 화면보다 해당 공지의 고정 주소가 적합함.

원문 변경·확인 실패·예정 종료 후 확인 대기는 관리자 목록에서 확인함. 점검 시각과 관리자의 확인 시각을 따로 저장함. 안전정보 정기 점검의 AI 호출은 0회임.
