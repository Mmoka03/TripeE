import { execFileSync } from 'node:child_process';
import { readdirSync } from 'node:fs';
import assert from 'node:assert/strict';

const base = process.argv[2] ?? 'origin/develop';
const git = (...args) => execFileSync('git', args, { encoding: 'utf8' }).trim();
const sha = git('rev-parse', '--verify', '--end-of-options', base + '^{commit}');
const dir = 'backend/db/migrations';
const number = (name) => {
  const match = /^V([1-9]\d*)__[a-z0-9_]+\.sql$/.exec(name);
  assert.ok(match && Number.isSafeInteger(Number(match[1])), '잘못된 Flyway 파일명: ' + name);
  return Number(match[1]);
};
const files = readdirSync(dir);
const versions = files.map(number);
assert.ok(
  versions.length && versions.length === new Set(versions).size,
  '비어 있거나 중복된 Flyway 버전',
);
const old = git('ls-tree', '--name-only', sha + ':' + dir)
  .split('\n')
  .filter((n) => /^V\d+__/.test(n));
const last = Math.max(0, ...old.map(number));
for (const name of old) {
  assert.ok(files.includes(name), '병합된 SQL의 삭제·이름 변경 금지: ' + name);
  assert.equal(
    git('hash-object', '--', dir + '/' + name),
    git('rev-parse', sha + ':' + dir + '/' + name),
    '병합된 SQL 변경 금지: ' + name,
  );
}
for (const name of files) {
  assert.ok(
    old.includes(name) || number(name) > last,
    '최신 버전 V' + last + ' 이후 번호를 사용하세요: ' + name,
  );
}
console.log('Flyway versions:', versions.sort((a, b) => a - b).join(', '));
