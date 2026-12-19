import { project } from './project.mjs';
// 기존 검수 DB를 읽기 전용으로 검사한다. 서버 기동이나 자료 등록은 하지 않는다.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { readFile } from 'node:fs/promises';

const fixture = JSON.parse(
  await readFile(new URL('../dev-data/city-examples-100.json', import.meta.url), 'utf8'),
);
const result = execFileSync(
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
  {
    cwd: new URL('../../', import.meta.url),
    encoding: 'utf8',
    input: `BEGIN READ ONLY;
      SET LOCAL search_path TO tripee;
      SELECT json_build_object(
        'examples', (SELECT json_agg(json_build_array(
          r.tagline, k.code, r.name_ko, r.name_en, r.latitude, r.longitude,
          c.visibility, c.published_revision_id IS NULL))
          FROM city c JOIN country k ON k.id=c.country_id
          JOIN city_revision r ON r.id=c.draft_revision_id AND r.city_id=c.id
          WHERE r.tagline LIKE '[city-examples-v1:%'),
        'cities', (SELECT count(*) FROM city),
        'activeLocks', (SELECT count(*) FROM city_edit_lock WHERE expires_at > now()),
        'expiredLocks', (SELECT count(*) FROM city_edit_lock WHERE expires_at <= now()),
        'missingPreparingBasics', (SELECT count(*) FROM city c
          LEFT JOIN city_revision r ON r.id=coalesce(c.published_revision_id, c.draft_revision_id) AND r.city_id=c.id
          WHERE c.visibility='PREPARING' AND (r.id IS NULL OR r.name_ko IS NULL OR r.name_en IS NULL
            OR r.latitude IS NULL OR r.longitude IS NULL)),
        'auditByVersion', (SELECT coalesce(json_agg(stats ORDER BY version), '[]') FROM (
          SELECT snapshot_schema_version AS version, count(*) AS publications,
            count(*) FILTER (WHERE safety_revision_ref_id IS NULL OR
              safety_revision_ref_id::text IS DISTINCT FROM (after_data #>> '{safety,revisionId}')) AS id_mismatch,
            count(*) FILTER (WHERE (after_data #>> '{safety,publishedAt}') IS NULL) AS missing_time,
            count(*) FILTER (WHERE (after_data #>> '{safety,publishedBy,id}') IS NULL) AS missing_actor,
            count(*) FILTER (WHERE after_data->>'schemaVersion' IS DISTINCT FROM snapshot_schema_version::text
              OR (after_data #>> '{country,nameKo}') IS NULL
              OR jsonb_typeof(after_data->'tags') IS DISTINCT FROM 'array') AS missing_metadata
          FROM audit_event WHERE action='PUBLISH' GROUP BY snapshot_schema_version) stats),
        'invalidRevisions', (SELECT count(*) FROM city c
          LEFT JOIN city_revision d ON d.id=c.draft_revision_id
          LEFT JOIN city_revision p ON p.id=c.published_revision_id
          WHERE (c.draft_revision_id IS NOT NULL AND
                 (d.city_id IS DISTINCT FROM c.id OR d.published_at IS NOT NULL))
             OR (c.published_revision_id IS NOT NULL AND
                 (p.city_id IS DISTINCT FROM c.id OR p.published_at IS NULL)))
      );
      COMMIT;`,
  },
);
const {
  examples,
  cities,
  activeLocks,
  expiredLocks,
  invalidRevisions,
  missingPreparingBasics,
  auditByVersion,
} = JSON.parse(result);
const expected = new Map(
  fixture.cities.map((c) => [
    c.tagline,
    [
      c.country.code,
      c.nameKo,
      c.nameEn,
      c.coordinates.latitude,
      c.coordinates.longitude,
      fixture.visibility,
      true,
    ],
  ]),
);
assert.equal(expected.size, 100, '기준 도시 100개의 식별 문구를 확인하세요.');
assert.equal(examples?.length, expected.size, 'DB의 예시 도시 수가 다릅니다.');
for (const [tagline, ...values] of examples) {
  assert.deepEqual(values, expected.get(tagline), tagline);
  expected.delete(tagline);
}
assert.equal(missingPreparingBasics, 0, '준비 중 도시의 이름과 좌표를 확인하세요.');
assert.equal(invalidRevisions, 0, '도시와 초안·게시본의 연결을 확인하세요.');
// 기존 v1 이력은 집계만 하고 게시 형식 변경 이후의 누락만 실패로 처리한다.
for (const row of auditByVersion) {
  if (row.version >= 2) {
    assert.equal(
      row.id_mismatch + row.missing_time + row.missing_actor + row.missing_metadata,
      0,
      '일반 게시 이력의 안전정보와 표시 문구를 확인하세요.',
    );
  }
}
// 다른 검수자가 편집 중일 수 있으므로 잠금 수는 참고용으로만 출력한다.
console.log({
  cities,
  examples: examples.length,
  invalidRevisions,
  activeLocks,
  expiredLocks,
  missingPreparingBasics,
  auditByVersion,
});
