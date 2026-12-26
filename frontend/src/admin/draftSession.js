import { draftToForm, draftToWrite, safetyToWrite, draftIssues } from './draftModel.js';

const lostCodes = new Set(['EDIT_LOCK_EXPIRED', 'EDIT_LOCK_NOT_OWNED', 'EDIT_LOCK_CHANGED']);

// 편집권은 메모리에만 보관함. 재진입 시 서버에서 본인 소유를 확인하고 새 토큰을 받음.
export class DraftSession {
  constructor(
    api,
    cityId,
    {
      now = Date.now,
      uuid = () => crypto.randomUUID(),
      schedule = (callback, delay) => setTimeout(callback, delay),
      cancel = (timer) => clearTimeout(timer),
    } = {},
  ) {
    Object.assign(this, { api, cityId, now, uuid, schedule, cancel });
    this.state = {
      phase: 'loading',
      form: null,
      dirty: false,
      errors: [],
      message: '',
      blocked: false,
      uncertain: false,
      tags: [],
      preview: null,
      publicationUncertain: false,
    };
    this.listeners = new Set();
    this.active = true;
    this.running = false;
    this.lease = null;
  }
  subscribe = (listener) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };
  snapshot = () => this.state;
  update(patch) {
    if (!this.active) return;
    if (patch.errors && !patch.invalidField) patch.invalidField = null;
    this.state = { ...this.state, ...patch };
    this.listeners.forEach((listener) => listener());
  }
  async open(resume = false) {
    if (this.running || this.state.publicationUncertain || this.state.phase === 'published') return;
    this.running = true;
    this.update({ phase: 'loading', errors: [], message: '' });
    try {
      if (!this.lease || this.state.blocked) {
        this.lease = null;
        const view = resume ? this.state.lockView : await this.api.lock(this.cityId);
        if (!this.active) return;
        if (view.isLocked && !resume) {
          this.update({ phase: 'locked', lockView: view });
          return;
        }
        const lease = view.isLocked
          ? await this.api.resumeLock(this.cityId, view.editorInstanceId, this.uuid())
          : await this.api.acquireLock(this.cityId, this.uuid());
        // 화면 종료 직전에 도착한 획득 응답도 반납해 불필요한 5분 대기를 줄임.
        if (!this.active) {
          await this.api.releaseLock(this.cityId, lease.leaseToken).catch(() => {});
          return;
        }
        this.lease = lease;
        this.armLease(lease);
      }
      let result;
      try {
        result = await this.api.draft(this.cityId, this.lease.leaseToken);
      } catch (error) {
        if (error.code !== 'DRAFT_NOT_FOUND') throw error;
        result = await this.api.createDraft(this.cityId, this.lease.leaseToken);
      }
      const tags = await this.api.tags();
      this.accept(result, true);
      this.update({ tags: tags.items });
    } catch (error) {
      this.fail(error, this.state.form ? 'editing' : 'error');
    } finally {
      this.running = false;
    }
  }
  accept(result, recovered = false) {
    this.etag = result.etag;
    const form = draftToForm(result.data);
    this.saved = JSON.stringify(draftToWrite(form));
    this.update({
      phase: 'editing',
      form,
      dirty: false,
      savedTagIds: [...form.tagIds],
      blocked: recovered ? false : this.state.blocked,
      connectionError: recovered ? false : this.state.connectionError,
      uncertain: false,
      errors: [],
      message: '',
      preview: null,
    });
  }
  change(edit) {
    if (this.running || !this.state.form || this.state.publicationUncertain) return;
    const form = edit(this.state.form);
    this.update({
      form,
      dirty: JSON.stringify(draftToWrite(form)) !== this.saved,
      message: '',
      errors: [],
      preview: null,
    });
  }
  fail(error, phase = 'editing') {
    const blocked = error.status === 401 || lostCodes.has(error.code);
    if (blocked) {
      this.photoUpload?.abort();
      this.cancel(this.heartbeatTimer);
      this.cancel(this.expiryTimer);
    }
    this.update({ phase, errors: [error.message], blocked: this.state.blocked || blocked });
  }
  armLease(value) {
    this.cancel(this.heartbeatTimer);
    this.cancel(this.expiryTimer);
    if (!this.active) return;
    const remaining = Math.max(0, Date.parse(value.expiresAt) - Date.parse(value.serverTime));
    this.expiryTimer = this.schedule(() => {
      this.photoUpload?.abort();
      this.cancel(this.heartbeatTimer);
      this.update({
        blocked: true,
        errors: ['편집 연결이 만료됐어요. 입력은 유지되지만 저장할 수 없어요.'],
      });
    }, remaining);
    this.heartbeatTimer = this.schedule(() => this.heartbeat(), 60_000);
  }
  async heartbeat() {
    if (!this.active || !this.lease || this.state.blocked || this.state.publicationUncertain)
      return;
    const token = this.lease.leaseToken;
    try {
      const heartbeat = await this.api.heartbeat(this.cityId, token);
      if (
        !this.active ||
        token !== this.lease?.leaseToken ||
        this.state.blocked ||
        this.state.publicationUncertain
      )
        return;
      this.armLease(heartbeat);
      if (this.state.connectionError) this.update({ connectionError: false, errors: [] });
    } catch (error) {
      if (!this.active || token !== this.lease?.leaseToken || this.state.publicationUncertain)
        return;
      this.fail(error, this.state.phase);
      this.update({ connectionError: true });
      if (!this.state.blocked) this.heartbeatTimer = this.schedule(() => this.heartbeat(), 60_000);
    }
  }
  async uploadPhoto(file, metadata, { altText = '', caption = '' } = {}) {
    const { form, phase, blocked, uncertain, connectionError, publicationUncertain } = this.state;
    if (
      !this.active ||
      this.running ||
      !this.lease ||
      phase !== 'editing' ||
      !form ||
      blocked ||
      uncertain ||
      connectionError ||
      publicationUncertain
    )
      return false;

    let displayOrder = 1;
    for (const photo of form.photos) {
      const order = Number(photo.displayOrder);
      if (!Number.isInteger(order) || order < 1 || order >= 2147483647) {
        this.update({
          errors: ['새 사진을 마지막에 추가할 수 있도록 기존 사진 순서를 확인해주세요.'],
        });
        return false;
      }
      displayOrder = Math.max(displayOrder, order + 1);
    }
    const token = this.lease.leaseToken;
    const controller = new AbortController();
    this.photoUpload = controller;
    this.running = true;
    this.update({ phase: 'uploading', errors: [], message: '', preview: null });
    try {
      const asset = await this.api.uploadPhoto(
        this.cityId,
        token,
        file,
        metadata,
        controller.signal,
      );
      if (!this.active || this.state.blocked || this.lease?.leaseToken !== token) return false;
      if (
        asset?.cityId !== this.cityId ||
        typeof asset.id !== 'string' ||
        !/^[1-9]\d{0,18}$/.test(asset.id) ||
        !asset.imageUrl ||
        form.photos.some((photo) => photo.asset.id === asset.id)
      ) {
        this.update({
          errors: ['업로드한 사진 정보를 확인할 수 없어 편집 목록에 추가하지 않았어요.'],
        });
        return false;
      }
      // 자산 등록은 초안 버전을 바꾸지 않으므로 편집 중인 폼에만 연결함.
      const photos = [...form.photos, { asset, displayOrder, altText, caption }];
      this.update({
        form: { ...form, photos },
        dirty: true,
        message: '사진을 편집 목록에 추가했어요. 초안을 저장하면 사진이 연결돼요.',
      });
      return true;
    } catch (error) {
      if (this.active && !this.state.blocked && this.lease?.leaseToken === token) this.fail(error);
      return false;
    } finally {
      this.photoUpload = null;
      this.running = false;
      this.update({ phase: 'editing' });
    }
  }
  async save() {
    if (
      this.running ||
      this.state.blocked ||
      this.state.uncertain ||
      this.state.connectionError ||
      this.state.publicationUncertain ||
      !this.lease ||
      !this.state.dirty
    )
      return false;
    const issues = draftIssues(this.state.form);
    if (issues.length) {
      this.update({
        errors: [...new Set(issues.map((issue) => issue.message))],
        invalidField: issues[0].field,
        message: '',
      });
      return false;
    }
    this.running = true;
    this.update({ phase: 'saving', errors: [], message: '' });
    try {
      const result = await this.api.saveDraft(
        this.cityId,
        this.lease.leaseToken,
        this.etag,
        draftToWrite(this.state.form),
      );
      this.accept(result);
      this.update({ message: '초안을 저장했어요. 공개 화면은 변경되지 않았습니다.' });
      return true;
    } catch (error) {
      this.fail(error);
      // 응답 유실 시 서버 저장 여부를 알 수 없으므로 동일 요청을 자동 재전송하지 않음.
      if (error.status === 412 || error.status >= 500) this.update({ uncertain: true });
      return false;
    } finally {
      this.running = false;
    }
  }
  expectedVersion() {
    return {
      expectedRevisionId: this.state.form.revisionId,
      expectedEditVersion: this.state.form.editVersion,
    };
  }
  async reviewSafety(publicRevisionId, safety) {
    if (
      this.running ||
      !this.lease ||
      !this.active ||
      this.state.blocked ||
      this.state.uncertain ||
      this.state.connectionError ||
      this.state.publicationUncertain
    )
      return false;
    const pending = this.state.dirty ? this.state.form : null;
    this.running = true;
    this.update({ phase: 'saving', errors: [], preview: null });
    try {
      const result = await this.api.reviewDraftSafety(this.cityId, this.lease.leaseToken, {
        ...this.expectedVersion(),
        reviewedPublicSafetyRevisionId: publicRevisionId,
        safety: safetyToWrite(safety),
      });
      this.accept(result);
      if (pending) {
        const form = { ...this.state.form };
        for (const key of [
          'nameKo',
          'nameEn',
          'tagline',
          'coordinates',
          'tagIds',
          'photos',
          'contentItems',
        ])
          form[key] = pending[key];
        this.update({ form, dirty: JSON.stringify(draftToWrite(form)) !== this.saved });
      }
      this.update({ message: '재검토한 안전정보를 도시 초안에 저장했어요.' });
      return true;
    } catch (error) {
      this.fail(error);
      if (error.code === 'DRAFT_VERSION_MISMATCH' || error.status >= 500)
        this.update({ uncertain: true });
      return false;
    } finally {
      this.running = false;
    }
  }
  async preparePublication() {
    if (
      this.running ||
      !this.active ||
      !this.lease ||
      this.state.blocked ||
      this.state.uncertain ||
      this.state.connectionError ||
      this.state.publicationUncertain
    )
      return false;
    // 저장에 성공한 버전을 기준으로 게시 가능 여부를 검사함.
    if (this.state.dirty && !(await this.save())) return false;
    if (!this.active || this.state.blocked || this.state.connectionError) return false;
    this.running = true;
    this.update({ phase: 'previewing', preview: null, errors: [], message: '' });
    try {
      const preview = await this.api.previewDraft(
        this.cityId,
        this.lease.leaseToken,
        this.expectedVersion(),
      );
      this.update({ phase: 'editing', preview });
      return true;
    } catch (error) {
      this.fail(error);
      if (error.code === 'DRAFT_VERSION_MISMATCH') this.update({ uncertain: true });
      return false;
    } finally {
      this.running = false;
    }
  }
  async publish() {
    const { preview } = this.state;
    if (
      this.running ||
      !this.active ||
      !this.lease ||
      !preview?.canPublish ||
      this.state.dirty ||
      this.state.blocked ||
      this.state.uncertain ||
      this.state.connectionError ||
      this.state.publicationUncertain ||
      preview.revisionId !== this.state.form.revisionId ||
      preview.editVersion !== this.state.form.editVersion
    )
      return false;
    this.running = true;
    this.update({ phase: 'publishing', errors: [], message: '' });
    try {
      const city = await this.api.publishDraft(
        this.cityId,
        this.lease.leaseToken,
        this.expectedVersion(),
      );
      if (city?.id !== this.cityId || city.visibility !== 'PUBLIC') {
        this.publicationUnknown();
        return false;
      }
      // 게시 트랜잭션에서 편집 잠금도 해제됨. 성공 후에는 heartbeat나 재게시를 보내지 않음.
      this.lease = null;
      this.cancel(this.heartbeatTimer);
      this.cancel(this.expiryTimer);
      this.update({
        phase: 'published',
        publishedCity: city,
        dirty: false,
        preview: null,
        errors: [],
        blocked: false,
        connectionError: false,
      });
      return true;
    } catch (error) {
      // 응답 유실은 게시 실패와 다름. 목록 확인 전까지 편집과 재전송을 멈춤.
      if (error.status >= 500 || !error.status) {
        this.publicationUnknown();
        return false;
      }
      this.fail(error);
      this.update({ preview: null });
      if (error.code === 'DRAFT_VERSION_MISMATCH') this.update({ uncertain: true });
      return false;
    } finally {
      this.running = false;
    }
  }
  publicationUnknown() {
    this.cancel(this.heartbeatTimer);
    this.cancel(this.expiryTimer);
    this.update({
      phase: 'editing',
      publicationUncertain: true,
      preview: null,
      errors: [],
      message: '게시 결과를 확인하지 못했어요.',
    });
  }
  async close() {
    if (this.running) return false;
    this.running = true;
    this.update({ phase: 'closing' });
    try {
      if (this.lease) await this.api.releaseLock(this.cityId, this.lease.leaseToken);
      this.lease = null;
      this.dispose();
      return true;
    } catch (error) {
      if (error.status === 401 || lostCodes.has(error.code)) {
        this.lease = null;
        this.dispose();
        return true;
      }
      this.fail(error);
      return false;
    } finally {
      this.running = false;
    }
  }
  dispose() {
    this.active = false;
    this.photoUpload?.abort();
    this.cancel(this.heartbeatTimer);
    this.cancel(this.expiryTimer);
    if (this.lease) {
      const token = this.lease.leaseToken;
      this.lease = null;
      this.api.releaseLock(this.cityId, token).catch(() => {});
    }
  }
}
