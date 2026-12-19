# 관리자 백엔드와 PostgreSQL 검수

저장소 루트에서 Node.js 24, pnpm, JDK 21, Docker Compose를 사용한다. 관리자 API 요청과 SQL로 결과를 확인한다. 화면 상태, 접근성, 지도 표현은 검수 범위에서 제외한다.

## 자동 검사

```sh
pnpm --dir tools/dev-data install --frozen-lockfile
pnpm --dir tools/db-validation install --frozen-lockfile
pnpm --dir tools/api-contract install --frozen-lockfile
node --test tools/admin-review/client.test.mjs tools/dev-data/city-examples.test.mjs
node tools/db-validation/validate.mjs
(cd backend && ./gradlew build postgresContainerTest --rerun-tasks)
node tools/api-contract/validate.mjs
node tools/api-contract/verify-integration.mjs
```

마지막 검사는 전체 PostgreSQL 테스트에서 수집한 응답을 사용한다. 특정 테스트만 실행했다면 전체 테스트를 다시 실행한다.

## 전용 DB 준비

`infra/.env.example`을 참고해 `infra/.env`에 별도 DB 포트와 비밀번호를 설정한다. 개발용 DB와 포트를 공유하지 않는다. 다음 예시는 macOS의 zsh 기준이다.

```sh
export TRIPEE_REVIEW_PROJECT=tripee-admin-review
export TRIPEE_API_ORIGIN=http://127.0.0.1:8080
export TRIPEE_REVIEW_CREDENTIALS=.local-archive/admin-review-credentials.json
docker compose -p "$TRIPEE_REVIEW_PROJECT" -f infra/compose.yaml --env-file infra/.env up -d --wait db
docker compose -p "$TRIPEE_REVIEW_PROJECT" -f infra/compose.yaml --env-file infra/.env run --rm --no-deps db-provision
node tools/admin-review/prepare-local.mjs
```

기본 프로젝트 이름에는 하이픈과 영문 소문자·숫자로 된 접미사를 붙일 수 있다. 각 환경은 별도 복제본에서 실행해 로컬 자격 증명과 등록 기록이 섞이지 않도록 한다. 계정 준비 시 기존 비밀번호는 변경하지 않는다. `infra/.env`와 `.local-archive/`는 공유하지 않는다.

[백엔드 안내](../../backend/README.md)에 따라 같은 DB 설정으로 별도 터미널에서 postgres 프로필 서버를 실행한다. 서버 포트와 TRIPEE_API_ORIGIN을 일치시킨다. 기존 볼륨도 서버를 시작하기 전에 db-provision을 다시 실행한다.

## 실제 서버 검사 순서

```sh
node tools/admin-review/run-live.mjs
export TRIPEE_REVIEW_CITY_ID=$(node -p "require('./.local-archive/admin-live-review-result.json').browserCityId")
node tools/admin-review/run-validation.mjs
node tools/admin-review/run-pagination.mjs
node tools/dev-data/import-city-examples.mjs
node tools/dev-data/import-city-examples.mjs
node tools/admin-review/run-city-examples.mjs
node tools/admin-review/check-postgres.mjs
node --test tools/api-contract/live-public.test.mjs
```

1. 두 관리자 계정으로 인증, 편집권 충돌, 사진, 초안, 안전정보 재검토, 게시, 공개 범위, 삭제 및 감사 이력을 확인한다. 실행마다 후속 검사용 비공개 도시와 출처·이력이 남는다.
2. 해당 도시에서 422 오류 경로와 실패 후 원본·버전 보존을 확인한다. 마지막 정상 저장으로 버전이 증가한다.
3. 검수용 출처 101건과 도시 3건을 보충하고 페이지 경계와 조건 변경 시 커서 거부를 확인한다.
4. [도시 예시 100개](../../docs/city-examples-100.md)를 등록하고 재실행 결과가 신규 0건, 재사용 100건인지 확인한다. 조회와 SQL 검사로 원본·좌표·상태·게시 이력을 대조한다.
5. 공개 계약 테스트는 해당 상태의 도시가 없으면 그 상세 검사를 건너뛴다. 두 상태를 모두 검사하려면 별도 PUBLIC 게시본과 PREPARING 예시가 필요하다.

결과는 터미널과 `.local-archive/`의 JSON에 기록된다. 실패하면 실행을 중지하고 서버와 DB 연결, 계정 파일 및 직전 요청 반영 여부를 확인한다.
