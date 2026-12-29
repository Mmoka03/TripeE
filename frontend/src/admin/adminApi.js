export class AdminApiError extends Error {
  constructor(status, code, message) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

const messages = {
  INVALID_CREDENTIALS: '아이디 또는 비밀번호를 확인해주세요.',
  SESSION_EXPIRED: '로그인 시간이 만료됐어요. 다시 로그인해주세요.',
  AUTH_REQUIRED: '관리자 로그인이 필요해요.',
  CSRF_INVALID: '로그인 상태를 다시 확인해야 해요. 한 번 더 시도해주세요.',
  FORBIDDEN: '이 작업에 접근할 권한이 없어요.',
  EDIT_LOCK_HELD: '다른 편집 창에서 이 도시를 수정하고 있어요.',
  EDIT_LOCK_NOT_OWNED: '편집권이 다른 창으로 넘어갔어요. 입력 내용은 유지됩니다.',
  EDIT_LOCK_EXPIRED: '편집권이 만료됐어요. 저장본을 다시 불러와 편집을 시작해주세요.',
  EDIT_LOCK_CHANGED: '편집 상태가 변경됐어요. 다시 확인해주세요.',
  RESOURCE_VERSION_MISMATCH: '서버의 초안이 변경됐어요. 저장본을 다시 확인해주세요.',
  VALIDATION_FAILED: '저장할 수 없는 입력이 있어요. 길이·순서·좌표와 출처 근거를 확인해주세요.',
  SAFETY_CHANGED: '안전정보가 변경됐어요. 안전정보 재검토가 필요합니다.',
  SAFETY_VERSION_MISMATCH: '다른 관리자가 안전정보를 게시했어요. 최신 게시본을 다시 확인해주세요.',
  DRAFT_VERSION_MISMATCH: '초안이 변경됐어요. 저장본을 다시 불러온 뒤 게시 내용을 확인해주세요.',
  PUBLICATION_NOT_READY: '게시 조건이 달라졌어요. 게시 전 확인을 다시 실행해주세요.',
  PREPARING_REQUIRES_REVISION: '준비 중인 도시에는 한글명과 영문명, 좌표가 필요해요.',
  DRAFT_NOT_FOUND: '초안이 없어졌어요. 도시 상태를 다시 확인해주세요.',
  INITIAL_DRAFT_REQUIRED: '게시한 적 없는 도시의 첫 초안은 폐기할 수 없어요.',
};

const photoMessages = {
  413: '사진이 비어 있거나 10 MiB를 초과했어요. 파일 크기를 확인해주세요.',
  415: '사진 파일의 실제 형식을 확인해주세요. JPEG, PNG, WebP를 지원해요.',
  422: '사진의 출처와 이용 조건, 해상도(4천만 픽셀 이하)를 확인해주세요.',
};

const photoPath = (cityId, id) =>
  '/cities/' + encodeURIComponent(cityId) + '/photo-assets/' + encodeURIComponent(id);

function validId(value) {
  return (
    typeof value === 'string' &&
    /^[1-9]\d{0,18}$/.test(value) &&
    BigInt(value) <= 9223372036854775807n
  );
}

function validCountry(country) {
  return (
    validId(country?.id) &&
    typeof country.code === 'string' &&
    /^[A-Z]{2}$/.test(country.code) &&
    typeof country.nameKo === 'string' &&
    country.nameKo.trim() !== '' &&
    typeof country.nameEn === 'string' &&
    country.nameEn.trim() !== ''
  );
}

function invalidResponse() {
  return new AdminApiError(
    502,
    'INVALID_RESPONSE',
    '서버 응답을 확인하지 못했어요. 다시 시도해주세요.',
  );
}

function citySnapshot(result, id) {
  const city = result?.data;
  if (
    !validId(city?.id) ||
    city.id !== id ||
    !validCountry(city.country) ||
    ![city.nameKo, city.nameEn].every(
      (name) => name === null || (typeof name === 'string' && name.trim()),
    ) ||
    (city.coordinates != null &&
      (!Number.isFinite(city.coordinates.latitude) ||
        !Number.isFinite(city.coordinates.longitude))) ||
    !['PUBLIC', 'HIDDEN', 'PREPARING'].includes(city.visibility) ||
    (city.publishedRevisionId !== null && !validId(city.publishedRevisionId)) ||
    !/^"[^"\s]+"$/.test(result.etag) ||
    (city.draftRevisionId === null
      ? city.draftEditVersion !== null
      : !validId(city.draftRevisionId) ||
        typeof city.draftEditVersion !== 'string' ||
        !/^(0|[1-9]\d*)$/.test(city.draftEditVersion))
  )
    throw invalidResponse();
  return result;
}

const writeHeaders = (token, etag) => ({ 'X-Edit-Lock-Token': token, 'If-Match': etag });

function photoBody(metadata, file) {
  const body = new FormData();
  if (file) body.set('file', file);
  if (metadata.evidence?.size) body.set('evidence', metadata.evidence);
  const details = {
    sourceUrl: metadata.sourceUrl?.trim() || null,
    creatorName: metadata.creatorName?.trim() || null,
    licenseName: metadata.licenseName?.trim() || null,
    licenseUrl: metadata.licenseUrl?.trim() || null,
    usageNote: metadata.usageNote?.trim() || null,
    rightsConfirmed: metadata.rightsConfirmed,
    sourceKind: metadata.sourceKind,
    workTitle: metadata.workTitle?.trim() || null,
  };
  body.set('metadata', new Blob([JSON.stringify(details)], { type: 'application/json' }));
  return body;
}

export function createAdminApi(fetchImpl = globalThis.fetch) {
  // 비밀번호와 CSRF 토큰을 브라우저 저장소에 기록하지 않음. 세션 쿠키는 서버가 관리함.
  let csrf = null;

  async function request(
    path,
    { method = 'GET', body, signal, extraHeaders, versioned = false, expectedStatus, guard } = {},
  ) {
    const headers = { Accept: 'application/json', ...extraHeaders };
    if (method !== 'GET') {
      if (!csrf) {
        const issued = await request('/csrf', { signal: signal ?? guard });
        (signal ?? guard)?.throwIfAborted();
        csrf = issued;
      }
      headers[csrf.headerName] = csrf.token;
    }
    // multipart 경계 문자열은 브라우저가 실제 본문과 함께 생성함.
    const multipart = body instanceof FormData;
    if (body !== undefined && !multipart) headers['Content-Type'] = 'application/json';
    if (method !== 'GET') (signal ?? guard)?.throwIfAborted();
    let response;
    try {
      response = await fetchImpl(`/api/v1/admin${path}`, {
        method,
        headers,
        signal,
        credentials: 'same-origin',
        cache: 'no-store',
        body: multipart ? body : JSON.stringify(body),
      });
    } catch (error) {
      if (signal?.aborted || error.name === 'AbortError') throw error;
      throw new AdminApiError(
        503,
        'NETWORK_ERROR',
        '서버에 연결하지 못했어요. 연결 상태를 확인하고 다시 시도해주세요.',
      );
    }
    if (!response.ok) {
      let problem;
      try {
        problem = await response.json();
      } catch {
        /* 빈 오류 응답도 같은 형식으로 처리함. */
      }
      const code = (typeof problem?.code === 'string' && problem.code) || 'REQUEST_FAILED';
      if (response.status === 401 || code === 'CSRF_INVALID') csrf = null;
      throw new AdminApiError(
        response.status,
        code,
        (multipart && photoMessages[response.status]) ||
          messages[code] ||
          (response.status === 404
            ? '도시를 찾을 수 없어요. 목록을 다시 확인해주세요.'
            : '요청을 처리하지 못했어요. 잠시 후 다시 시도해주세요.'),
      );
    }
    if (expectedStatus && response.status !== expectedStatus) throw invalidResponse();
    if (response.status === 204) return null;
    if (!response.headers.get('content-type')?.includes('application/json'))
      throw invalidResponse();
    try {
      const data = await response.json();
      if (!versioned) return data;
      const etag = response.headers.get('etag');
      if (!etag) throw new Error('Missing ETag');
      return { data, etag };
    } catch (error) {
      if (signal?.aborted || error.name === 'AbortError') throw error;
      throw invalidResponse();
    }
  }

  return {
    resetCsrf() {
      csrf = null;
    },
    session: (signal) => request('/session', { signal }),
    async login(loginId, password, signal) {
      const session = await request('/session', {
        method: 'POST',
        body: { loginId, password },
        signal,
      });
      // 로그인 시 서버가 세션과 CSRF 토큰을 교체하므로 다음 변경 요청 전에 다시 발급받음.
      csrf = null;
      return session;
    },
    async logout(signal) {
      await request('/session', { method: 'DELETE', signal });
      csrf = null;
    },
    activity: (event, signal) =>
      request('/session/activity', { method: 'POST', body: { event }, signal }),
    async countries(signal) {
      const data = await request('/countries', { signal });
      if (!Array.isArray(data?.items) || !data.items.every(validCountry)) throw invalidResponse();
      return data;
    },
    async cityDuplicates(body, signal) {
      const data = await request('/cities/duplicates', { method: 'POST', body, signal });
      if (!Array.isArray(data?.items)) throw invalidResponse();
      const ids = new Set();
      for (const item of data.items) {
        if (
          !validId(item?.id) ||
          ids.has(item.id) ||
          !['PUBLIC', 'HIDDEN', 'PREPARING'].includes(item.visibility) ||
          ![item.nameKo, item.nameEn].every((name) => name === null || typeof name === 'string') ||
          typeof item.nameMatch !== 'boolean' ||
          typeof item.coordinateMatch !== 'boolean' ||
          !(item.nameMatch || item.coordinateMatch) ||
          (item.coordinateMatch && (!body.coordinates || !item.coordinates)) ||
          (item.coordinates !== null &&
            (!Number.isFinite(item.coordinates?.latitude) ||
              !Number.isFinite(item.coordinates?.longitude)))
        )
          throw invalidResponse();
        ids.add(item.id);
      }
      return data.items;
    },
    async createCity(body, signal) {
      const data = await request('/cities', { method: 'POST', body, signal });
      const city = data?.city;
      if (
        !validId(city?.id) ||
        !validCountry(city.country) ||
        city.country.id !== body.countryId ||
        !validId(data.draftRevisionId) ||
        city.draftRevisionId !== data.draftRevisionId
      )
        throw invalidResponse();
      return data;
    },
    cities({ q = '', visibility = '', cursor, signal } = {}) {
      const query = new URLSearchParams({ limit: '20' });
      if (q.trim()) query.set('q', q.trim());
      if (visibility) query.set('visibility', visibility);
      if (cursor) query.set('cursor', cursor);
      return request(`/cities?${query}`, { signal });
    },
    city: (id, signal) => request(`/cities/${encodeURIComponent(id)}`, { signal }),
    async cityVersion(id, signal) {
      const result = await request(`/cities/${encodeURIComponent(id)}`, {
        signal,
        versioned: true,
        expectedStatus: 200,
      });
      return citySnapshot(result, id);
    },
    async changeVisibility(id, token, etag, visibility, signal) {
      if (!['HIDDEN', 'PREPARING'].includes(visibility))
        throw new AdminApiError(400, 'INVALID_VISIBILITY', '변경할 도시 상태를 확인해주세요.');
      const result = await request(`/cities/${encodeURIComponent(id)}`, {
        method: 'PATCH',
        signal,
        body: { visibility },
        extraHeaders: writeHeaders(token, etag),
        versioned: true,
        expectedStatus: 200,
      });
      if (result.data?.visibility !== visibility) throw invalidResponse();
      return citySnapshot(result, id);
    },
    deleteCity: (id, token, etag, signal) =>
      request(`/cities/${encodeURIComponent(id)}`, {
        method: 'DELETE',
        signal,
        extraHeaders: writeHeaders(token, etag),
        expectedStatus: 204,
      }),
    discardDraft: (id, token, etag, signal) =>
      request(`/cities/${encodeURIComponent(id)}/draft`, {
        method: 'DELETE',
        signal,
        extraHeaders: writeHeaders(token, etag),
        expectedStatus: 204,
      }),
    tags: (signal) => request('/tags', { signal }),
    safetyChecks: (signal) => request('/safety-source-checks', { signal }),
    cityAudit: (cityId, cursor, signal) => {
      const query = new URLSearchParams();
      if (cityId != null && cityId !== '') query.set('cityRefId', cityId);
      query.set('limit', '20');
      if (cursor) query.set('cursor', cursor);
      return request(`/audit-events?${query}`, { signal });
    },
    auditEvent: (id, signal) => request('/audit-events/' + encodeURIComponent(id), { signal }),
    safety: (id, signal) =>
      request(`/cities/${encodeURIComponent(id)}/safety`, { signal, versioned: true }),
    publishSafety: (id, etag, body) =>
      request(`/cities/${encodeURIComponent(id)}/safety`, {
        method: 'PUT',
        body,
        extraHeaders: { 'If-Match': etag },
        versioned: true,
      }),
    countrySafety: (code, signal) =>
      request(`/countries/${encodeURIComponent(code)}/safety`, { signal, versioned: true }),
    countrySafetyRevision: (code, revisionId, signal) =>
      request(
        `/countries/${encodeURIComponent(code)}/safety/revisions/${encodeURIComponent(revisionId)}`,
        { signal },
      ),
    publishCountrySafety: (code, etag, body) =>
      request(`/countries/${encodeURIComponent(code)}/safety`, {
        method: 'PUT',
        body,
        extraHeaders: { 'If-Match': etag },
        versioned: true,
      }),
    reviewDraftSafety: (id, token, body) =>
      request(`/cities/${encodeURIComponent(id)}/draft/safety-reviews`, {
        method: 'POST',
        body,
        extraHeaders: { 'X-Edit-Lock-Token': token },
        versioned: true,
      }),
    sources: (q, signal) =>
      request(`/source-documents?${new URLSearchParams({ q, limit: '20' })}`, { signal }),
    createSource: (body) => request('/source-documents', { method: 'POST', body }),
    lock: (id) => request(`/cities/${encodeURIComponent(id)}/edit-lock`),
    acquireLock: (id, editorInstanceId, guard) =>
      request(`/cities/${encodeURIComponent(id)}/edit-lock`, {
        method: 'POST',
        // 전송 후에는 응답에서 토큰을 받아 취소된 작업의 편집권도 반납함.
        guard,
        body: { editorInstanceId },
      }),
    resumeLock: (id, expectedEditorInstanceId, editorInstanceId) =>
      request(`/cities/${encodeURIComponent(id)}/edit-lock/resumptions`, {
        method: 'POST',
        body: { expectedEditorInstanceId, editorInstanceId },
      }),
    heartbeat: (id, token) =>
      request(`/cities/${encodeURIComponent(id)}/edit-lock/heartbeats`, {
        method: 'POST',
        extraHeaders: { 'X-Edit-Lock-Token': token },
      }),
    releaseLock: (id, token) =>
      request(`/cities/${encodeURIComponent(id)}/edit-lock`, {
        method: 'DELETE',
        extraHeaders: { 'X-Edit-Lock-Token': token },
      }),
    draft: (id, token, signal) =>
      request(`/cities/${encodeURIComponent(id)}/draft`, {
        signal,
        extraHeaders: { 'X-Edit-Lock-Token': token },
        versioned: true,
      }),
    createDraft: (id, token) =>
      request(`/cities/${encodeURIComponent(id)}/draft`, {
        method: 'POST',
        extraHeaders: { 'X-Edit-Lock-Token': token },
        versioned: true,
      }),
    photoRights: (id, signal) => request(photoPath(id, 'rights'), { signal }),
    photoEvidence: (city, id, signal) => request(photoPath(city, id) + '/evidence', { signal }),
    holdEvidence: (city, id, retentionHold) =>
      request(photoPath(city, id) + '/evidence/hold', { method: 'PUT', body: { retentionHold } }),
    updateRights(city, asset, action, values) {
      return request(photoPath(city, asset.id) + '/' + action, {
        method: 'POST',
        extraHeaders: action === 'block' ? {} : { 'If-Match': '"' + asset.rightsVersion + '"' },
        body: action === 'review' ? photoBody(values) : values,
      });
    },
    uploadPhoto(id, token, file, metadata, signal) {
      const body = photoBody(metadata, file);
      return request(`/cities/${encodeURIComponent(id)}/photo-assets`, {
        method: 'POST',
        body,
        signal,
        extraHeaders: { 'X-Edit-Lock-Token': token },
      });
    },
    saveDraft: (id, token, etag, body) =>
      request(`/cities/${encodeURIComponent(id)}/draft`, {
        method: 'PUT',
        body,
        extraHeaders: writeHeaders(token, etag),
        versioned: true,
      }),
    previewDraft: (id, token, body) =>
      request(`/cities/${encodeURIComponent(id)}/draft/preview`, {
        method: 'POST',
        body,
        extraHeaders: { 'X-Edit-Lock-Token': token },
      }),
    publishDraft: (id, token, body) =>
      request(`/cities/${encodeURIComponent(id)}/draft/publications`, {
        method: 'POST',
        body,
        extraHeaders: { 'X-Edit-Lock-Token': token },
      }),
  };
}
