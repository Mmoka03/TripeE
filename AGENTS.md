# TripeE DB 작업

- DB 구조를 바꾸기 전에 [Flyway 인계 안내](docs/backend/flyway.md)와 최신 `origin/develop`의 `backend/db/migrations/`를 확인한다.
- 변경은 `V<다음 정수>__<영문_설명>.sql`로 추가한다. 병합된 파일과 적용 이력은 수정하지 않는다. 기존 데이터 보존과 이전 버전 호환성을 검토한다.
- 앱 권한은 `infra/provision-backend.sql`에 최소 범위로 추가한다. 앱 계정으로 Flyway를 실행하지 않는다.
- 브랜치를 바꿔도 DB는 유지된다. 충돌이 예상되면 별도 Compose 프로젝트와 포트로 검증한다. 기존 볼륨 초기화, 임의의 baseline·repair나 사용자 데이터 삭제로 충돌을 해결하지 않는다.
- `node tools/db/check-migrations.mjs`, `pnpm test:db`와 격리 PostgreSQL 검사를 수행한다. PR에는 변경 버전, 기존 데이터 영향, 실행한 검사와 미검증 항목을 남긴다. 병합 직전에 develop의 최신 버전과 겹치는지 다시 확인한다.
