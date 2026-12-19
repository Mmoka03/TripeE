# Docker 개발 DB 실행

## 목적

기본 Compose 구성은 PostgreSQL 18과 앱 계정 준비를 담당함. Spring Boot는 호스트에서 실행하거나 아래 예시처럼 별도 컨테이너로 실행할 수 있음. 프론트는 Vite에서 실행하며 `/api` 요청을 `127.0.0.1:8080`으로 전달함.

## 시작 전 준비

- Docker Desktop 또는 Docker Engine과 Docker Compose v2가 필요함.
- Compose 설정과 PostgreSQL 환경 파일은 `infra/`에 모아 둠. 기존에 루트 `.env`를 사용했다면 PostgreSQL 설정값을 `infra/.env`로 옮겨 기존 접속 정보를 유지함.
- 기본 Compose 프로젝트명은 기존과 같은 `tripee`임. 예전에 다른 프로젝트명으로 DB를 시작했다면 같은 이름을 `-p`로 지정해 기존 볼륨에 연결함.
- `.env`는 Git에 올리지 않음.

## 실행

저장소 루트에서 아래 명령으로 시작함. 이후 이 문서의 Compose 명령은 모두 `infra/`에서 실행함.

```sh
cd infra
cp -n .env.example .env
# 처음 만들었다면 .env에서 로컬 비밀번호를 설정한 뒤 실행함.
docker compose up -d --wait db
docker compose ps
docker compose logs -f db
```

호스트는 `127.0.0.1:5433`으로 제한하며, 컨테이너 내부 PostgreSQL 포트는 `5432`임. 로컬 DB 관리 도구의 연결 정보는 아래와 같음.

```text
host: localhost
port: 5433
database: tripee
username: tripee_app
password: .env의 POSTGRES_PASSWORD 값
```

초기 DDL은 기본 `public`이 아닌 `tripee` 스키마에 테이블을 생성함. 생성 여부는 아래처럼 확인함.

```sh
docker compose exec db psql -U tripee_app -d tripee -c '\dt tripee.*'
```

포트가 이미 사용 중이면 `.env`의 `POSTGRES_HOST_PORT`만 변경함. 팀 전체가 같은 비밀번호를 Git으로 공유하지 않으며, 필요한 경우 별도 안전한 채널에서 합의함.

이미지는 기존 볼륨을 생성한 OS 계열과 동일한 `postgres:18.6-trixie`로 고정함. 버전 변경 시 별도 검증 후 팀에 공유함. 필수 환경변수가 비어 있으면 Compose 단계에서 오류로 중단함. `--wait`는 DB healthcheck 완료를 기다리며, healthcheck 자체가 스키마 생성 성공까지 보장하지 않으므로 위 테이블 확인도 수행함.

기존 볼륨에서는 `POSTGRES_USER`와 `POSTGRES_PASSWORD`에 처음 DB를 생성할 때의 관리 계정과 비밀번호를 사용함.

PowerShell에서는 `infra/`에서 최초 한 번 `Copy-Item .env.example .env`로 환경 파일을 준비함. 기존 `.env`가 있으면 복사를 생략함. 위 psql 예시의 계정·DB 이름은 예시값이므로 직접 변경했다면 함께 맞춤.

## Spring Boot 계정 준비

`POSTGRES_USER`는 DB를 초기화한 관리용 슈퍼유저임. Spring Boot에는 별도 로그인 `tripee_backend`를 사용함. 기존 볼륨과 새 볼륨 모두 위 단계로 DB가 준비된 뒤 아래 순서로 설정함.

1. `infra/.env`의 `TRIPEE_DB_PASSWORD`에 앱 전용 비밀번호를 입력함. 기존 환경 파일이면 이 키를 추가함.
2. `infra/`에서 `docker compose run --rm --no-deps db-provision`을 실행함. 일회성 컨테이너가 관리 계정으로 앱 로그인을 준비하고, 마지막에 앱 계정으로 새 TCP 연결을 열어 도시 테이블 읽기를 확인함.
3. Spring Boot에서 같은 앱 비밀번호를 사용함. 서버 설정과 검증 명령은 [백엔드 안내](../../backend/README.md)를 참고함.

앱 계정은 `tripee` 스키마에서 지도 핀·검색·태그·도시 상세에 필요한 데이터를 읽을 수 있음. 상세 조회에는 게시본의 사진 메타데이터, 콘텐츠, 안전정보와 공개 출처가 포함됨. 기존 계정은 위 준비 명령을 다시 실행해 새 조회 권한을 적용함. 허용 열은 [계정 설정 SQL](../../infra/provision-backend.sql)에서 확인함.

같은 계정 준비 명령을 다시 실행하면 기존 비밀번호를 유지하고 권한과 로그인을 재확인함. 비밀번호를 교체할 때는 관리자로 `psql`에 접속해 `\password tripee_backend`로 바꾼 후 `infra/.env`와 백엔드 실행 환경의 값을 맞춤.

기존 볼륨은 `db-provision`이 안전정보(002), 대표 경험 삽화(003), [사진 권리·초점·증빙(004)](../../backend/db/migrations/004-photo-rights.sql)을 차례로 적용한 뒤 앱 권한을 갱신함. 새 볼륨은 DB 초기화 시 같은 SQL을 적용함. 이미 적용한 버전은 건너뜀. 아래 결과에서 버전 2·3·4가 각 한 행씩 있는지 확인함.

```sh
docker compose exec db psql -U tripee_app -d tripee -c 'SELECT version, applied_at FROM tripee.schema_migration ORDER BY version'
```

004는 기존 사진의 파일 키·권리 확인 시각·노출 순서를 유지하고 초점을 (50, 50)으로 설정함. 기존 업로드 시각은 NULL로 남겨 24시간 미연결 정리에서 제외함. 이미 연결된 사진은 이관 시각을 최초 관측 시각으로 기록함. 이후 초안에 처음 저장한 사진은 연결을 해제해도 최초 연결 시각이 유지됨.

현재 프로비저닝은 기존 개발 DB에 사진 정리 대기 테이블 `tripee.photo_cleanup_job`도 생성함. 도시 삭제 시 사진 파일 정리 요청이 이 테이블에 저장되며 백엔드가 정리 실패 항목을 재시도함. 기존 볼륨에서는 새 백엔드 기동 전 이 명령을 다시 실행해 테이블과 권한을 적용함.

기존 작업은 유지하며 실패 횟수(`failure_count`)와 다음 실행 시각(`next_attempt_at`) 두 열만 갱신할 수 있게 함. 첫 실패 이후 1분부터 64분까지 두 배씩 재시도 간격을 늘림. 8회 연속 실패하거나 경로가 유효하지 않으면 다음 실행 시각을 NULL로 두어 자동 삭제를 중단함. 관리자는 원인을 점검하고 파일 경로와 참조 여부를 확인한 뒤 해당 작업만 실패 횟수 0과 현재 시각으로 되돌려 재개할 수 있음.

## API와 사진 파일 보관

PostgreSQL 볼륨 `tripee-postgres-data`에는 사진 정보와 파일 키가 저장됨. 파일은 API의 `TRIPEE_PHOTOS_DIRECTORY` 아래에 보관함. 원본은 `originals/`, 패널용은 `display/`, 확대용은 `large/`, 권리 증빙은 `evidence/`를 사용함. 기존 PNG는 저장 키의 상대 경로를 유지함. DB를 백업·이관할 때는 이 디렉터리도 함께 보존함.

- 호스트에서 `backend/`를 작업 폴더로 실행하면 기본 경로는 `backend/data/photos/`임. 다른 위치를 쓰면 실행 환경에 `TRIPEE_PHOTOS_DIRECTORY`를 절대 경로로 지정함.
- API 컨테이너는 Compose 네트워크의 `db:5432`에 연결함. 새 환경에서는 아래 예시의 별도 Docker 볼륨 `tripee-photo-data`를 사용함. 컨테이너를 교체해도 같은 볼륨을 같은 위치에 읽기·쓰기 가능하게 연결함.

컨테이너 예시는 기본 프로젝트명과 DB 이름을 사용함. 먼저 `backend/`에서 `./gradlew bootJar`(Windows는 `.\gradlew.bat bootJar`)로 JAR를 빌드함. `infra/`로 이동해 셸의 `TRIPEE_DB_PASSWORD`를 앱 비밀번호와 같게 설정함. `docker run`은 Compose의 `.env`를 자동으로 읽지 않음.

```sh
docker volume create tripee-photo-data
docker run --rm --name tripee-local-api --network tripee_default -p 127.0.0.1:8080:8080 -e SPRING_PROFILES_ACTIVE=postgres -e TRIPEE_DB_HOST=db -e POSTGRES_HOST_PORT=5432 -e POSTGRES_DB=tripee -e TRIPEE_DB_PASSWORD -e TRIPEE_PHOTOS_DIRECTORY=/data/photos -v tripee-photo-data:/data/photos -v "${PWD}/../backend/build/libs/tripee-backend.jar:/app.jar:ro" eclipse-temurin:21-jdk java -jar /app.jar
```

기존 호스트 사진을 계속 쓰려면 위 명령의 `-v tripee-photo-data:/data/photos`를 `-v "${PWD}/../backend/data/photos:/data/photos"`로 교체함. 프로젝트명을 변경했다면 네트워크도 해당 프로젝트의 기본 네트워크로 맞춤. API를 다시 시작한 뒤 같은 공개 도시의 첫 사진과 확대 사진이 열리는지 확인함.

## 초기 DDL 동작

[초기 DDL](../../backend/db/schema.sql)은 새 PostgreSQL 데이터 볼륨이 만들어질 때 한 번만 실행됨. 이는 해당 파일이 비어 있는 전용 DB의 초기 DDL이기 때문임. 이미 초기화된 볼륨에 DDL을 다시 실행하거나 기존 데이터를 지우지 않음.

후속 변경은 `backend/db/migrations/`의 버전 파일로 관리함. 기존 볼륨은 위의 계정 준비 명령으로 갱신함.

## 중지와 데이터 보존

위 예시의 별도 API 컨테이너를 사용 중이면 먼저 `docker stop tripee-local-api`로 종료함. 별도로 만든 `tripee-photo-data`는 Compose의 볼륨 정리 범위 밖에 있음.

```sh
docker compose stop db
docker compose down
```

두 명령 모두 named volume `tripee-postgres-data`를 유지하므로 데이터도 보존됨. 초기화가 꼭 필요한 개인 개발 DB일 때만 팀과 확인한 뒤 다음 명령을 사용함.

```sh
docker compose down --volumes
```

이 명령은 해당 Compose 프로젝트의 DB 데이터를 삭제하므로 공유 DB나 필요한 로컬 데이터를 대상으로 실행하지 않음.
