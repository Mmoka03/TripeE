# TripeE

세계지도에서 도시를 선택하고 여행 전 필요한 정보를 확인하는 서비스.
React와 Spring Boot를 사용하는 2인 포트폴리오 프로젝트로 진행 중임.

사용자 지도·검색·도시 상세와 관리자 로그인·도시 조회·초안 저장·게시를 Spring Boot API에 연결했음. 기존 교토 검수본을 개발 DB에 등록하는 도구를 제공함. 관리자는 도시·일본 전국 안전정보와 사진 공개 상태를 일반 초안과 별도로 관리할 수 있음.

## 실행

Node.js 24, pnpm 11.25.0을 사용함. 저장소 루트에서 실행함.

```sh
pnpm install --frozen-lockfile
pnpm --dir frontend install --frozen-lockfile
pnpm git:setup
pnpm dev
```

- 사용자 화면: http://127.0.0.1:5174/
- DB 없는 디자인 시연: http://127.0.0.1:5174/?demo=1
- 소개 페이지: http://127.0.0.1:5174/design/index.html
- 관리자 화면: http://127.0.0.1:5174/admin
- 관리자 편집 시연: http://127.0.0.1:5174/admin?demo=1
- 사용자 와이어프레임: http://127.0.0.1:5174/wireframe/index.html

디자인 시연은 Docker 없이 실행 가능함. 실제 도시 정보는 개발 DB와 백엔드가 필요하며 `/api` 요청을 Vite가 백엔드 8080 포트로 전달함. 지도는 인터넷 연결이 필요하며, 소개 페이지의 사진·영상·Pretendard 글꼴은 저장소에 포함함.
지도 스타일을 바꾸려면 `frontend/.env.example`을 `frontend/.env.local`로 복사해 수정함.

PostgreSQL은 Docker Compose에서 실행함. 새 DB는 `pnpm db:setup`, 기존 수동 관리 DB는 최초 1회 [Flyway 전환 절차](docs/backend/flyway.md)를 따름. [Docker 설정](docs/backend/docker-development.md)

Spring Boot 서버 실행과 TDD 개발 방법은 [백엔드 안내](backend/README.md)를 따름.
교토 데이터 등록과 실제 화면 확인은 [개발 데이터 안내](tools/dev-data/README.md)를 따름.
관리자 로그인에는 개발 DB에 등록된 계정이 필요함. 교토 등록 도구가 생성한 로컬 계정은 `.local-archive/kyoto-import-admin.json`에서 확인 가능하며 Git에 올리지 않음. 다른 환경에서는 해당 환경의 계정을 사용함.

## 화면에서 확인할 수 있는 기능

- 사용자 지도에서 도시·국가를 검색하고 핀을 선택하면 게시된 사진, 대표 경험, 여행 정보와 출처를 볼 수 있음. API 연결에 실패하면 오류를 표시함. 개발용 교토의 안전정보는 미확인 상태임.
- 관리자는 문안·태그·대표 경험 삽화·사진 초점과 출처를 초안에 저장함. 게시 전 검사를 통과하고 직접 게시한 버전만 지도에 반영됨.
- 사진별 긴급 비공개는 즉시 적용함. 재검수 후에도 공개 차단을 유지하며 관리자가 재공개를 선택해야 해제됨. [사진 관리 기준](docs/city-detail-policy.md)
- 디자인 시연에서는 다수 도시 핀과 모바일 탐색을, 관리자 시연에서는 A/B 편집권 경쟁과 안전정보 독립 게시·충돌 재검토를 확인할 수 있음.

## 디렉터리

```text
backend/          Spring Boot 서버와 JUnit 테스트
  db/migrations/  Flyway V1부터 시작하는 PostgreSQL 변경 이력
frontend/         React 사용자·관리자 화면과 Vite 환경 설정
docs/             기획·화면 정책, 조사 자료와 검수 기록
  backend/        API 계약, ERD, 개발 DB와 테스트 명세
infra/            로컬 Docker Compose와 PostgreSQL 환경 설정
tools/            API·DB·Git 규칙 검증과 Figma 내보내기 도구
```

## 검증

검증 도구의 의존성은 처음 한 번 설치함.

```sh
pnpm --dir tools/api-contract install --frozen-lockfile
pnpm --dir tools/db-validation install --frozen-lockfile
pnpm test
pnpm build
pnpm format:check
```

`pnpm test`는 관리자 시연·API 클라이언트·활동 보고·지도 묶음·소개 예제·공개 API 변환·교토 등록 자료·와이어프레임 생성·API 계약·DB 제약조건·Git 규칙을 검사함. PostgreSQL 다중 연결 검증은 백엔드의 `./gradlew postgresContainerTest`로 별도 실행함. 실행 중인 서버는 `pnpm --dir tools/api-contract test:live`로 확인함. 지도 번들의 크기 경고가 남아 있음.

대표 경험 삽화 목록은 프론트엔드·백엔드·OpenAPI에서 함께 사용함. 코드를 추가하거나 삭제하면 `pnpm api:generate` 후 `pnpm test:api`로 확인하고 목록과 생성된 명세를 같은 PR에 포함함. [검증 도구 안내](tools/README.md) · [백엔드 테스트 명세](docs/backend/testing/README.md)

## 문서 찾기

- **기획과 일정** · [프로젝트 범위와 진행 상태](docs/project-status.md) · [주차별 담당과 완료 기준](docs/weekly-development-plan.md) · [도시 갱신과 첫해 운영비 검토안](docs/operating-cost-review.md) · [협업 규칙](CONTRIBUTING.md)
- **화면과 검수** · [프론트엔드와 지도 설정](frontend/README.md) · [관리자 구현과 검수 기록](docs/admin-implementation-v1.md) · [디자인 자산 출처](docs/design-assets.md)
- **API와 데이터베이스** · [API 정책](docs/backend/api-v1.md) · [OpenAPI](docs/backend/openapi-v1.json) · [ERD](docs/backend/erd-v2.md) · [DB 제약조건](docs/backend/db-constraints-v1.md) · [데이터 접근 방식](docs/backend/backend-database-access.md)
- **콘텐츠** · [교토 문안·사진 검수본](docs/kyoto-content-draft.md) · [교토 조사 출처](docs/kyoto-research.md) · [안전정보 신뢰도 결정 사항과 미결 안건](docs/source-reliability-scrum-review.md)
