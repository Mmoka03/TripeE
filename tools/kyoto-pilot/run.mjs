import { mkdirSync, renameSync, writeFileSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { resolve } from 'node:path';
import { observe } from './observe.mjs';
import { readOfficialSource, sources } from './sources.mjs';

const dayMs = 86_400_000;
const pilotDays = 14;
const directory = fileURLToPath(new URL('../../.local-archive/kyoto-pilot/', import.meta.url));
const cities = [{ id: 'kyoto', sources: sources.map((source) => source.url) }];
const byUrl = new Map(sources.map((source) => [source.url, source]));

function kstParts(date) {
  const local = new Date(date.getTime() + 9 * 3_600_000).toISOString();
  return { day: local.slice(0, 10), half: Number(local.slice(11, 13)) < 12 ? 'AM' : 'PM' };
}

function plusDays(day, count) {
  return new Date(Date.parse(day) + count * dayMs).toISOString().slice(0, 10);
}

export function initialize(db) {
  db.exec('PRAGMA busy_timeout=1500');
  db.exec(
    'CREATE TABLE IF NOT EXISTS pilot (id INTEGER PRIMARY KEY CHECK(id=1), first_day TEXT NOT NULL, data TEXT NOT NULL)',
  );
  db.exec(
    'CREATE TABLE IF NOT EXISTS runs (id INTEGER PRIMARY KEY, observed_at TEXT NOT NULL, slot TEXT UNIQUE, data TEXT NOT NULL)',
  );
}

export async function run(
  db,
  { now = new Date(), manual = false, download = readOfficialSource } = {},
) {
  // 로컬 실험 파일 하나만 잠금. 작업이 중단되면 중간 상태와 횟수 기록도 함께 롤백됨.
  db.exec('BEGIN IMMEDIATE');
  try {
    const { day, half } = kstParts(now);
    const pilot = db.prepare('SELECT first_day,data FROM pilot WHERE id=1').get();
    const firstDay = pilot?.first_day ?? day;
    const slot = manual ? null : day + '/' + half;
    if (day < firstDay || day >= plusDays(firstDay, pilotDays)) {
      db.exec('ROLLBACK');
      return { skipped: 'outside observation period' };
    }
    if (slot && db.prepare('SELECT id FROM runs WHERE slot=?').get(slot)) {
      db.exec('ROLLBACK');
      return { skipped: 'automatic window already recorded', slot };
    }
    const saved = pilot ? JSON.parse(pilot.data) : { observer: {}, http: {} };
    const measurements = [];
    const observedAt = now.toISOString();
    const result = await observe({
      state: saved.observer,
      cities,
      now: observedAt,
      manual,
      async readSource(url) {
        try {
          const record = await download(byUrl.get(url), saved.http[url]);
          saved.http[url] = record;
          measurements.push({ url, ...record });
          return record.digest;
        } catch (error) {
          measurements.push({ url, error: error.cause?.code ?? error.message });
          throw error;
        }
      },
    });
    saved.observer = result.state;
    const data = { stats: result.stats, reviews: result.reviews, measurements };
    db.prepare('INSERT INTO runs(observed_at,slot,data) VALUES (?,?,?)').run(
      observedAt,
      slot,
      JSON.stringify(data),
    );
    db.prepare(
      'INSERT INTO pilot(id,first_day,data) VALUES (1,?,?) ON CONFLICT(id) DO UPDATE SET data=excluded.data',
    ).run(firstDay, JSON.stringify(saved));
    db.exec('COMMIT');
    return { observedAt, slot, ...data };
  } catch (error) {
    db.exec('ROLLBACK');
    throw error;
  }
}

export function report(db) {
  const pilot = db.prepare('SELECT first_day FROM pilot WHERE id=1').get();
  if (!pilot) return { status: 'no observations' };
  const rows = db.prepare('SELECT observed_at,slot,data FROM runs ORDER BY id').all();
  const totals = {};
  const reviews = [];
  const bySource = {};
  for (const row of rows) {
    const data = JSON.parse(row.data);
    for (const [name, n] of Object.entries(data.stats)) totals[name] = (totals[name] ?? 0) + n;
    for (const entry of data.reviews) reviews.push({ observedAt: row.observed_at, ...entry });
    for (const measurement of data.measurements) {
      const url = measurement.url;
      const summary = (bySource[url] ??= { successes: 0, failures: 0, bytesRead: 0 });
      if (measurement.error) {
        summary.failures++;
        summary.lastError = measurement.error;
      } else {
        summary.successes++;
        summary.bytesRead += measurement.bytes;
        summary.lastSuccess = row.observed_at;
        delete summary.lastError;
      }
    }
  }
  const autoRuns = rows.filter((row) => row.slot !== null).length;
  return {
    firstDayKst: pilot.first_day,
    lastDayKst: plusDays(pilot.first_day, pilotDays - 1),
    automaticWindows: autoRuns,
    plannedWindows: pilotDays * 2,
    manualRuns: rows.length - autoRuns,
    lastObservation: rows.at(-1)?.observed_at,
    totals,
    bySource,
    reviews,
  };
}

function writeSummary(result) {
  if (!result.totals) return;
  const stats = result.totals;
  const lines = [
    '# 교토 자동 갱신 관측 결과',
    '',
    result.firstDayKst + ' ~ ' + result.lastDayKst + ' (한국 시간)',
    '',
    '자동 관측 ' +
      result.automaticWindows +
      '/' +
      result.plannedWindows +
      '회 · 수동 ' +
      result.manualRuns +
      '회',
    '마지막 관측 ' + result.lastObservation + ' (UTC)',
    '',
    '원문 확인 ' +
      stats.sourcesRead +
      '건 · 최초 ' +
      stats.baselines +
      ' · 동일 ' +
      stats.unchanged +
      ' · 변경 ' +
      stats.changed +
      ' · 실패 ' +
      stats.failed,
    '모델 호출 ' +
      stats.modelCalls +
      '회 · 입력 ' +
      stats.inputTokens +
      '토큰 · 출력 ' +
      stats.outputTokens +
      '토큰',
    '',
    '| 출처 | 성공 | 실패 | 수신량(바이트) |',
    '| --- | ---: | ---: | ---: |',
  ];
  for (const source of sources) {
    const row = result.bySource[source.url];
    if (row)
      lines.push(
        '| [' +
          source.label +
          '](' +
          source.url +
          ') | ' +
          row.successes +
          ' | ' +
          row.failures +
          ' | ' +
          row.bytesRead +
          ' |',
      );
  }
  lines.push(
    '',
    '## 검토 이력',
    '',
    '변경은 자료 비교 결과임. 안전 경보의 발령·해제나 도시 적용 여부는 원문으로 검토해야 함.',
  );
  if (!result.reviews.length) lines.push('', '현재까지 검토 이벤트 0건.');
  for (const entry of result.reviews) {
    const kind = { changed: '변경', failed: '수집 실패', recovered: '접근 복구' }[entry.kind];
    lines.push(
      '- ' +
        entry.observedAt +
        ' · ' +
        kind +
        ' · [' +
        byUrl.get(entry.url).label +
        '](' +
        entry.url +
        ')',
    );
  }
  const file = resolve(directory, 'report.md');
  const temp = file + '.' + process.pid + '.tmp';
  writeFileSync(temp, lines.join('\n') + '\n', 'utf8');
  renameSync(temp, file);
}

async function main() {
  const command = process.argv[2] ?? 'report';
  if (!['run', 'manual', 'report'].includes(command))
    throw new Error('expected run, manual or report');
  mkdirSync(directory, { recursive: true });
  const db = new DatabaseSync(resolve(directory, 'observations.sqlite'));
  try {
    initialize(db);
    const result =
      command === 'report' ? report(db) : await run(db, { manual: command === 'manual' });
    writeSummary(command === 'report' ? result : report(db));
    console.log(JSON.stringify(result, null, 2));
    if (result.stats?.failed > 0) process.exitCode = 2;
  } finally {
    db.close();
  }
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
  await main();
}
