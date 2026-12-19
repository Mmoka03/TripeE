export class AdminApiError extends Error {
  constructor(status, problem = {}) {
    super(problem.detail || '요청을 처리하지 못했어요. 다시 확인해주세요.');
    this.status = status;
    this.code = problem.code || 'REQUEST_FAILED';
    this.violations = problem.violations || [];
    this.traceId = problem.traceId;
  }
}

// 인증·편집 토큰을 URL이나 파일에 기록하지 않음.
export function createAdminApi(fetcher) {
  let csrf = null;
  let csrfRequest = null;
  async function request(path, { method = 'GET', body, etag, token, signal } = {}) {
    if (!path.startsWith('/admin/')) throw new Error('관리자 API 경로를 확인해주세요.');
    const headers = { Accept: 'application/json' };
    const changing = method !== 'GET';
    if (changing) {
      if (!csrf) await refreshCsrf();
      headers[csrf.headerName] = csrf.token;
    }
    if (etag) headers['If-Match'] = etag;
    if (token) headers['X-Edit-Lock-Token'] = token;
    const multipart = body instanceof FormData;
    if (body !== undefined && !multipart) headers['Content-Type'] = 'application/json';
    let response;
    try {
      response = await fetcher(`/api/v1${path}`, {
        method,
        headers,
        credentials: 'same-origin',
        cache: 'no-store',
        signal,
        body: body === undefined ? undefined : multipart ? body : JSON.stringify(body),
      });
    } catch (error) {
      if (error.name === 'AbortError') throw error;
      throw new AdminApiError(503, {
        code: 'NETWORK_ERROR',
        detail: changing
          ? '서버 응답을 받지 못했어요. 처리됐을 수 있으니 현재 상태를 확인한 뒤 다시 시도해주세요.'
          : '서버에 연결하지 못했어요. 잠시 후 다시 시도해주세요.',
      });
    }
    let data = null;
    if (response.status !== 204) {
      try {
        data = await response.json();
      } catch {
        throw new AdminApiError(response.ok ? 502 : response.status, {
          code: 'INVALID_RESPONSE',
          detail: '서버 응답을 읽지 못했어요. 현재 상태를 다시 확인해주세요.',
        });
      }
    }
    if (!response.ok) {
      if (response.status === 401 || data?.code === 'CSRF_INVALID') csrf = null;
      // 변경 요청을 자동 재전송하면 중복 생성·게시될 수 있으므로 사용자 재확인을 받음.
      throw new AdminApiError(response.status, data || {});
    }
    return { data, etag: response.headers.get('ETag') };
  }
  async function refreshCsrf() {
    if (!csrfRequest)
      csrfRequest = request('/admin/csrf')
        .then(({ data }) => {
          if (!data?.headerName || !data?.token) throw new AdminApiError(502);
          csrf = data;
        })
        .finally(() => {
          csrfRequest = null;
        });
    return csrfRequest;
  }
  return {
    request,
    async login(loginId, password) {
      csrf = null;
      await refreshCsrf();
      await request('/admin/session', { method: 'POST', body: { loginId, password } });
      csrf = null;
      await refreshCsrf();
      return (await request('/admin/session')).data;
    },
    async current() {
      return (await request('/admin/session')).data;
    },
    async logout() {
      await request('/admin/session', { method: 'DELETE' });
      csrf = null;
    },
  };
}

export function localOrigin(value = process.env.TRIPEE_API_ORIGIN || 'http://127.0.0.1:8080') {
  const url = new URL(value);
  if (
    url.protocol !== 'http:' ||
    !['localhost', '127.0.0.1', '[::1]'].includes(url.hostname) ||
    url.username ||
    url.password ||
    url.search ||
    url.hash ||
    url.pathname !== '/'
  )
    throw new Error('로컬 HTTP 서버 주소를 확인하세요.');
  return url;
}

export function client(origin, requests = []) {
  const cookies = new Map();
  return createAdminApi(async (path, options) => {
    const headers = new Headers(options.headers);
    if (cookies.size) headers.set('Cookie', [...cookies].map(([k, v]) => `${k}=${v}`).join('; '));
    const started = performance.now();
    const response = await fetch(new URL(path, origin), {
      ...options,
      headers,
      redirect: 'error',
      signal: AbortSignal.timeout(30000),
    });
    for (const cookie of response.headers.getSetCookie()) {
      const pair = cookie.split(';')[0],
        index = pair.indexOf('=');
      cookies.set(pair.slice(0, index), pair.slice(index + 1));
    }
    requests.push({
      method: options.method,
      path,
      status: response.status,
      durationMs: Math.round((performance.now() - started) * 100) / 100,
    });
    return response;
  });
}

const nullable = (value) => (typeof value === 'string' ? value.trim() || null : (value ?? null));
const sourceWrite = (source) => ({
  sourceDocumentId: source.sourceDocumentId || source.sourceDocument.id,
  evidenceNote: nullable(source.evidenceNote),
  reviewAction: source.reviewAction || 'KEEP',
});
export function safetyWrite(value) {
  return {
    reviewState: value.reviewState,
    items: value.items.map((item) => ({
      ...Object.fromEntries(
        [
          'kind',
          'assessment',
          'officialLevel',
          'scopeType',
          'originalScopeText',
          'cityCoverage',
          'cityScopeNote',
          'title',
          'body',
          'displayOrder',
          'effectiveFrom',
          'effectiveUntil',
        ].map((key) => [key, nullable(item[key])]),
      ),
      sources: item.sources.map(sourceWrite),
    })),
  };
}
export function draftWrite(draft) {
  return {
    nameKo: nullable(draft.nameKo),
    nameEn: nullable(draft.nameEn),
    coordinates: draft.coordinates,
    tagline: nullable(draft.tagline),
    tagIds: [...draft.tagIds],
    photos: draft.photos.map((photo) => ({
      photoAssetId: photo.photoAssetId || photo.asset.id,
      displayOrder: photo.displayOrder,
      altText: nullable(photo.altText),
      caption: nullable(photo.caption),
    })),
    contentItems: draft.contentItems.map((item) => ({
      id: item.id ?? null,
      kind: item.kind,
      title: nullable(item.title),
      body: nullable(item.body),
      displayOrder: item.displayOrder,
      isSelected: item.isSelected,
      sources: item.sources.map(sourceWrite),
    })),
    safetyDraft: draft.safetyDraft === null ? null : safetyWrite(draft.safetyDraft),
  };
}
export const expectedVersion = (draft) => ({
  expectedRevisionId: draft.revisionId,
  expectedEditVersion: draft.editVersion,
});

export async function acquire(api, path) {
  const { data } = await api.request(path + '/edit-lock', {
    method: 'POST',
    body: { editorInstanceId: crypto.randomUUID() },
  });
  return data.leaseToken;
}
