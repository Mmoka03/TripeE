# Flyway 전환과 기능 브랜치 작업

A(Windows)와 B(Mac)는 각자 로컬 PostgreSQL을 유지한다. SQL과 검증 코드는 Git으로 공유한다. 교토 초안과 업로드 파일은 각 PC에 남는다. 명령은 **저장소 루트**에서 실행한다. Docker Compose v2, Node 24와 pnpm 11.25가 필요하다. 로컬 Java 설치 없이 Docker에서 Flyway 12.4.0이 실행된다.

## B가 처음 받을 때

**Apple Silicon Mac**에서는 Docker Desktop이 Flyway 12.4.0을 `linux/amd64`로 에뮬레이션한다. Compose와 `backend/tools/run-postgres-tests.py`에 이미 지정돼 있으므로 별도 설정 파일이나 전역 `DOCKER_DEFAULT_PLATFORM` 지정은 필요 없다. PostgreSQL은 Mac의 기본 아키텍처로 실행한다.

1. 진행 중인 변경은 개인 브랜치에 보존한다. 이 PR이 병합되면 깨끗한 작업 폴더에서 `git switch develop`, `git pull --ff-only origin develop`을 실행한다. 병합 전 검수는 PR 브랜치와 별도 Compose 프로젝트를 사용한다.
2. [Docker 설정](docker-development.md)에 따라 `infra/.env`를 준비한다. 기존 볼륨은 프로젝트명과 DB 이름, 관리 계정, 앱 비밀번호를 유지한다. 기본 프로젝트명은 `tripee`이다. 다른 이름으로 사용했다면 같은 터미널에서 `COMPOSE_PROJECT_NAME`을 지정한다.
3. 새 DB 또는 Flyway 전환을 완료한 DB는 `pnpm db:setup`을 실행한다. 예전 SQL로 만든 DB는 아래 절차로 **한 번만** 전환한다.
4. `pnpm db:info`로 현재 버전과 대기 항목을 보고 `pnpm db:validate`를 실행한다. 최초 도입 기준으로 V5까지 적용되고 이후 대기 항목이 없어야 한다. [백엔드 실행](../../backend/README.md) 후 교토 조회와 관리자 초안 저장을 확인한다.

## 기존 볼륨 최초 전환

백엔드와 자료 입력 작업을 먼저 중지한다. 기존 볼륨 이름과 프로젝트명을 확인하고 사진 파일도 별도 보관한다. 아래 명령은 **현재 선택한 프로젝트의 DB를 변경**한다. DB가 이미 실행 중이면 첫 명령을 생략할 수 있다.

```sh
docker compose -f infra/compose.yaml up -d --wait --no-recreate db
docker compose -f infra/compose.yaml ps
pnpm db:adopt
pnpm db:info
pnpm db:validate
```

- 전환 도구가 기존 이력과 주요 테이블·열을 읽기 전용으로 대조한다. 기존 구조를 수동으로 편집했다면 먼저 변경을 비교한다. 이 검사는 전체 스키마 차이를 탐지하지 않는다.
- `.local-archive/db-backups/`에 PostgreSQL 전체 덤프를 만들고 `pg_restore`로 읽을 수 있는지 확인한다. 민감한 자료가 포함될 수 있으므로 커밋하지 않는다. 덤프에는 외부 사진 파일과 클러스터 전역 역할이 포함되지 않는다.
- V1만 있는 DB는 1, 002까지는 2, 002·003이면 3, 002~004이면 4를 기준으로 등록한다. 예를 들어 기존 003 DB는 3을 등록하고 V4·V5를 적용한다. #15에서 재시도 열을 이미 추가한 경우 V5는 해당 값과 수동 점검 상태를 유지한다.
- 기존 `tripee.schema_migration`은 과거 기록으로만 남긴다. 이후 적용 여부와 체크섬은 `tripee.flyway_schema_history`에서 관리한다. 자동 기준 등록과 스키마 초기화는 비활성화했다.
- 이력이 불일치하면 중지하고 원본 SQL과 실제 구조를 비교한다. 전환 도중 실패하면 `pnpm db:info`와 백업 경로부터 확인한다. 기준 등록이 성공한 뒤에는 원인 수정 후 `pnpm db:setup`을 재실행한다. 복원이 필요하면 **별도 빈 DB**에 덤프를 복원해 검증한다. 기존 볼륨이나 이력을 삭제하지 않는다.

## 매번 기능 브랜치에서 작업할 때

```sh
git fetch origin develop
git switch -c feature/city-timezone origin/develop
pnpm db:setup
```

- **DB 변경이 없으면** 평소처럼 기능만 개발한다. 새 변경을 받은 뒤 서버를 실행하기 전에 `pnpm db:setup`을 실행한다. 이 명령은 DB 기동, Flyway 변경 적용·검증, 앱 권한 갱신과 접속 확인을 차례대로 수행한다.
- **DB 변경이 있으면** 서로 작업 내용을 공유하고 병합 순서를 정한다. [마이그레이션 폴더](../../backend/db/migrations/)에 새 SQL 한 개를 추가한다. 예를 들어 현재 마지막 번호가 5일 때 `V6__add_city_timezone.sql`을 사용한다. 새 테이블 이름에는 `tripee.`를 명시한다. 트랜잭션과 이력 관리는 Flyway에 맡긴다. SQL마다 `BEGIN`·`COMMIT`을 붙이지 않는다.
- 앱에 필요한 권한은 [권한 SQL](../../infra/provision-backend.sql)에 추가한다. Spring Boot는 제한된 `tripee_backend`로 실행한다. 관리 계정 비밀번호를 앱에 전달하지 않는다.
- SQL, 앱 코드, 권한, 검증 사례를 같은 PR에 담는다. `node tools/db/check-migrations.mjs`, `pnpm test:db`, `pnpm db:setup`, `pnpm db:validate`를 실행한다. 격리 통합 검사는 `backend`에서 `./gradlew postgresContainerTest`로 실행한다. 기존 데이터에 미치는 영향과 복구 계획을 PR에 적는다.

## 두 사람이 같은 번호를 선택했다면

먼저 병합된 변경은 그대로 둔다. 뒤 PR에서 최신 develop을 반영하고 아직 공유 DB에 적용하지 않은 SQL을 다음 번호로 조정한다. 같은 테이블이나 제약을 건드렸다면 적용 순서와 데이터 변환을 함께 검토한다. 이미 공유된 SQL은 수정하지 않고 후속 버전을 추가한다.

Git 브랜치를 바꿔도 DB 상태는 남는다. 각 브랜치에서 실험한 SQL을 이미 적용했다면 기존 데이터가 있는 볼륨을 초기화하지 말고 별도 DB에서 순서를 다시 검증한다. 브랜치마다 다른 프로젝트명과 포트를 사용할 수 있다.

```sh
# Mac
export COMPOSE_PROJECT_NAME=tripee-b-city
export POSTGRES_HOST_PORT=55434
pnpm db:setup
```

```powershell
# Windows PowerShell
$env:COMPOSE_PROJECT_NAME = 'tripee-a-city'
$env:POSTGRES_HOST_PORT = '55435'
pnpm db:setup
```

같은 터미널에서 백엔드도 동일한 포트로 실행한다. 새 프로젝트는 빈 볼륨이므로 필요한 검수 데이터를 별도로 준비한다. 기본 프로젝트로 돌아갈 때는 해당 환경변수를 해제한다.
