import { createHash } from 'node:crypto';

// 교토 검수 자료의 접근 안내·시간표·PDF와 기상청의 공식 장기 피드를 관측함.
export const sources = [
  {
    label: '후시미이나리 접근 안내',
    format: 'html',
    requiredText: /Inari Station/i,
    url: 'https://inari.jp/en/access/',
  },
  {
    label: '간사이 공항버스 교토 시간표',
    format: 'html',
    requiredText: /Kyoto Station/i,
    url: 'https://www.kate.co.jp/en/timetable/detail/KY',
  },
  {
    label: 'Peach 운항계획 PDF',
    format: 'pdf',
    url: 'https://www.flypeach.com/application/files/8917/9245/8562/20261021_W26_20261025-20270327_int_JP.pdf',
  },
  {
    label: '일본 기상청 장기 피드의 교토 관련 목록',
    format: 'atom',
    url: 'https://www.data.jma.go.jp/developer/xml/feed/extra_l.xml',
  },
];

const byteLimit = 16 * 1024 * 1024;

export function comparableContent(format, bytes) {
  if (format === 'pdf') {
    if (!bytes.subarray(0, 5).equals(Buffer.from('%PDF-'))) throw new Error('expected PDF');
    return bytes;
  }
  const text = bytes.toString('utf8');
  if (format === 'atom') {
    if (!/<feed\b/.test(text) || !/<\/feed>/.test(text))
      throw new Error('expected complete Atom feed');
    const entries = text.match(/<entry\b[^>]*>[\s\S]*?<\/entry>/g);
    if (!entries?.length) throw new Error('empty or unsupported Atom feed');
    // 京都 지방기상대가 발행한 항목만 추적함. 전국 공지의 도시 적용 판단은 별도임.
    const kyoto = entries.filter((entry) => /<name>\s*京都地方気象台\s*<\/name>/.test(entry));
    return JSON.stringify(kyoto.map((entry) => entry.trim()).sort());
  }
  if (!/<html\b/i.test(text) || !/<\/html\s*>/i.test(text))
    throw new Error('expected complete HTML');
  // JavaScript 전용 자료나 첨부에만 있는 내용은 별도의 출처로 등록해야 함.
  const body = (text.match(/<body\b[^>]*>([\s\S]*?)<\/body\s*>/i)?.[1] ?? '')
    .replace(/<!--[\s\S]*?-->/g, ' ')
    .replace(/<(script|style)\b[^>]*>[\s\S]*?<\/\1\s*>/gi, ' ');
  const links = [...body.matchAll(/\bhref\s*=\s*(["'])(.*?)\1/gi)].map((match) => match[2]);
  const visible = body
    .replace(/<[^>]+>/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
  if (visible.length < 40) throw new Error('empty or unreadable HTML');
  return JSON.stringify([visible, links]);
}

export async function readOfficialSource(source, previous) {
  const parserVersion = 1;
  const headers = { 'User-Agent': 'TripeE-Kyoto-Pilot/1.0' };
  if (previous?.parserVersion === parserVersion) {
    if (previous.etag) headers['If-None-Match'] = previous.etag;
    else if (previous.lastModified) headers['If-Modified-Since'] = previous.lastModified;
  }
  const response = await fetch(source.url, { headers, signal: AbortSignal.timeout(25_000) });
  if (response.status === 304 && previous?.digest && previous.parserVersion === parserVersion) {
    return { ...previous, bytes: 0, status: 304 };
  }
  if (!response.ok) throw new Error('HTTP ' + response.status);
  if (new URL(response.url).hostname !== new URL(source.url).hostname)
    throw new Error('unexpected redirect host');
  const chunks = [];
  let length = 0;
  for await (const chunk of response.body) {
    length += chunk.length;
    if (length > byteLimit) throw new Error('source exceeds 16 MiB');
    chunks.push(chunk);
  }
  const content = comparableContent(source.format, Buffer.concat(chunks));
  if (source.requiredText && !source.requiredText.test(content))
    throw new Error('unexpected page content');
  return {
    parserVersion,
    digest: createHash('sha256').update(content).digest('hex'),
    bytes: length,
    status: response.status,
    etag: response.headers.get('etag'),
    lastModified: response.headers.get('last-modified'),
  };
}
