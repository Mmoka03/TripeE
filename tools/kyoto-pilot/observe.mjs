import { createHash } from 'node:crypto';

const kstOffset = 9 * 60 * 60 * 1000;
const automaticAttemptsPerDay = 2;
const batchSize = 8;

async function readHash(url, readSource) {
  try {
    const content = await readSource(url);
    if ((typeof content !== 'string' && !Buffer.isBuffer(content)) || content.length === 0) {
      return null;
    }
    return createHash('sha256').update(content).digest('hex');
  } catch {
    return null;
  }
}

export async function observe({ state = {}, cities, now, manual = false, readSource }) {
  if (typeof readSource !== 'function') throw new TypeError('readSource must be a function');
  const day = new Date(Date.parse(now) + kstOffset).toISOString().slice(0, 10);
  const cityRecords = new Map(Object.entries(state.cities ?? {}));
  const sourceRecords = new Map(Object.entries(state.sources ?? {}));
  const reviews = [];
  const stats = {
    citiesChecked: 0,
    citiesSkipped: 0,
    sourcesRead: 0,
    baselines: 0,
    unchanged: 0,
    changed: 0,
    failed: 0,
    modelCalls: 0,
    inputTokens: 0,
    outputTokens: 0,
  };

  const citySources = new Map();
  for (const { id, sources } of cities) {
    const cityId = String(id);
    if (!citySources.has(cityId)) citySources.set(cityId, new Set());
    const urls = citySources.get(cityId);
    for (const url of sources) urls.add(url);
  }

  const eligibleUrls = new Set();
  for (const [id, urls] of citySources) {
    const previous = cityRecords.get(id);
    if (!manual) {
      const attempts = previous?.day === day ? previous.attempts : 0;
      if (previous?.day > day || attempts >= automaticAttemptsPerDay) {
        stats.citiesSkipped++;
        continue;
      }
      cityRecords.set(id, { day, attempts: attempts + 1 });
    }
    stats.citiesChecked++;
    for (const url of urls) eligibleUrls.add(url);
  }

  const urls = [...eligibleUrls];
  stats.sourcesRead = urls.length;
  for (let start = 0; start < urls.length; start += batchSize) {
    const batch = urls.slice(start, start + batchSize);
    const hashes = await Promise.all(batch.map((url) => readHash(url, readSource)));
    for (const [index, url] of batch.entries()) {
      const hash = hashes[index];
      const previous = sourceRecords.get(url);
      if (hash === null) {
        stats.failed++;
        sourceRecords.set(url, { ...previous, failed: true });
        reviews.push({ url, kind: 'failed' });
        continue;
      }

      const changed = Boolean(previous?.hash && previous.hash !== hash);
      if (!previous?.hash) stats.baselines++;
      else if (changed) stats.changed++;
      else stats.unchanged++;

      sourceRecords.set(url, { hash, failed: false });
      if (previous?.failed) reviews.push({ url, kind: 'recovered' });
      if (changed) reviews.push({ url, kind: 'changed' });
    }
  }

  return {
    state: {
      ...state,
      cities: Object.fromEntries(cityRecords),
      sources: Object.fromEntries(sourceRecords),
    },
    stats,
    reviews,
  };
}
