import { project } from './project.mjs';
// tools/dev-data의 bcryptjs를 사용함. 기존 계정 비밀번호를 변경하지 않음.
import { createRequire } from 'node:module';
import { randomBytes } from 'node:crypto';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

const require = createRequire(new URL('../dev-data/package.json', import.meta.url));
const bcrypt = require('bcryptjs');
const root = fileURLToPath(new URL('../../', import.meta.url));
const directory = new URL('../../.local-archive/', import.meta.url);
const credentialFile = new URL('admin-review-credentials.json', directory);
const quote = (value) => `'${value.replaceAll("'", "''")}'`;
function sql(statement) {
  const result = spawnSync(
    'docker',
    [
      'compose',
      '-p',
      project,
      '-f',
      'infra/compose.yaml',
      '--env-file',
      'infra/.env',
      'exec',
      '-T',
      'db',
      'sh',
      '-c',
      'exec psql -X -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"',
    ],
    { cwd: root, input: statement, encoding: 'utf8' },
  );
  if (result.status !== 0)
    throw new Error('검수 전용 DB 연결에 실패했습니다. Compose 프로젝트와 DB 상태를 확인해주세요.');
  return result.stdout.trim();
}
await mkdir(directory, { recursive: true });
let credentials;
if (existsSync(credentialFile)) credentials = JSON.parse(await readFile(credentialFile, 'utf8'));
else {
  const count = sql(
    "SELECT count(*) FROM tripee.admin_account WHERE login_id IN ('review-admin-a','review-admin-b')",
  );
  if (count !== '0')
    throw new Error('기존 검수 계정의 로컬 자격 증명이 없습니다. 비밀번호를 변경하지 않습니다.');
  credentials = {
    loginA: 'review-admin-a',
    loginB: 'review-admin-b',
    password: randomBytes(24).toString('base64url'),
  };
  await writeFile(credentialFile, JSON.stringify(credentials), { mode: 0o600, flag: 'wx' });
}
const hash = await bcrypt.hash(credentials.password, 12);
sql(`BEGIN;
INSERT INTO tripee.admin_account(login_id,password_hash,display_name) VALUES
(${quote(credentials.loginA)},${quote(hash)},'검수 관리자 A'),
(${quote(credentials.loginB)},${quote(hash)},'검수 관리자 B') ON CONFLICT (login_id) DO NOTHING;
INSERT INTO tripee.country(code,name_ko,name_en) VALUES ('JP','일본','Japan') ON CONFLICT (code) DO NOTHING;
INSERT INTO tripee.tag(code,label_ko,label_en) VALUES ('REVIEW','검수','Review') ON CONFLICT (code) DO NOTHING;
COMMIT;`);
console.log('전용 DB의 검수 관리자·사전 준비 완료. 비밀번호는 로컬 자격 증명 파일에서 확인함.');
