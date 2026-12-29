import React, { useEffect, useRef, useState } from 'react';
import { cityInput, registrationStep, locationLabel } from './cityCreation';
import './city-create.css';

const empty = { countryId: '', nameKo: '', nameEn: '', tagline: '', latitude: '', longitude: '' };

export default function AdminCityCreate({
  api,
  onCreated,
  onExisting,
  onCancel,
  onUnauthorized,
  onGuardChange,
}) {
  const [values, setValues] = useState(empty);
  const [countries, setCountries] = useState(null);
  const [loadError, setLoadError] = useState('');
  const [attempt, setAttempt] = useState(0);
  const [errors, setErrors] = useState({});
  const [notice, setNotice] = useState('');
  const [phase, setPhase] = useState('');
  const [matches, setMatches] = useState(null);
  const [beforeFailure, setBeforeFailure] = useState(null);
  const uncertain = beforeFailure !== null;
  const step = matches?.length ? registrationStep(cityInput(values).body, matches) : null;
  const request = useRef(null);
  const form = useRef(null);
  const result = useRef(null);
  const busy = !!phase;
  const dirty = Object.values(values).some(Boolean);

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    setLoadError('');
    const timeout = setTimeout(() => {
      controller.abort();
      setLoadError('국가 목록을 불러오는 시간이 길어지고 있어요. 다시 시도해 주세요.');
    }, 20000);
    api
      .countries(signal)
      .then(({ items }) => {
        if (!signal.aborted)
          setCountries([...items].sort((a, b) => a.nameKo.localeCompare(b.nameKo, 'ko')));
      })
      .catch((error) => {
        if (signal.aborted) return;
        if (error.status === 401) onUnauthorized(error);
        else setLoadError('국가 목록을 불러오지 못했어요.');
      })
      .finally(() => clearTimeout(timeout));
    return () => {
      clearTimeout(timeout);
      controller.abort();
    };
  }, [api, attempt, onUnauthorized]);

  function canLeave() {
    return (
      !request.current &&
      (!dirty ||
        window.confirm(
          uncertain
            ? '이미 등록된 도시는 목록에서 확인할 수 있어요. 입력 화면을 닫을까요?'
            : '입력한 내용을 지우고 나갈까요?',
        ))
    );
  }
  useEffect(() => {
    onGuardChange(canLeave);
    function warn(event) {
      if (dirty || request.current) {
        event.preventDefault();
        event.returnValue = '';
      }
    }
    window.addEventListener('beforeunload', warn);
    return () => {
      window.removeEventListener('beforeunload', warn);
      onGuardChange(() => true);
    };
  }, [dirty, uncertain, onGuardChange]);
  useEffect(() => {
    form.current.querySelector('h1').focus({ preventScroll: true });
    return () => {
      request.current?.abort();
      request.current = null;
    };
  }, []);
  useEffect(() => {
    if (!busy && (matches || notice || uncertain)) result.current?.focus();
  }, [matches, notice, busy, uncertain]);

  function change(event) {
    const { name, value } = event.target;
    const next = { ...values, [name]: name === 'tagline' ? value.replace(/[\r\n]+/g, ' ') : value };
    setValues(next);
    if (Object.keys(errors).length) setErrors(cityInput(next).errors || {});
    setMatches(null);
    setNotice('');
  }

  async function submit(action) {
    if (request.current) return;
    const { errors: invalid, body } = cityInput(values);
    if (invalid) {
      setErrors(invalid);
      const field = form.current.elements.namedItem(Object.keys(invalid)[0]);
      field?.focus({ preventScroll: true });
      requestAnimationFrame(() => {
        if (field === document.activeElement)
          field.closest('label')?.scrollIntoView({ block: 'center' });
      });
      return;
    }
    const controller = new AbortController();
    request.current = controller;
    const { signal } = controller;
    const timer = setTimeout(() => controller.abort(), 20000);
    let posting = false;
    let found;
    setNotice('');
    try {
      setPhase('이름과 위치를 확인하고 있어요…');
      found = await api.cityDuplicates(body, signal);
      if (signal.aborted) throw new Error('조회 시간이 초과됐어요.');
      // 응답을 잃은 뒤에는 조회만 허용함. 확인하지 않은 동명 도시가 생기면 다시 선택받음.
      if (
        uncertain ||
        registrationStep(body, found, action === 'separate' ? matches : []) !== 'create'
      ) {
        if (!uncertain && !found.length)
          setNotice('기존 도시 정보가 바뀌었어요. 등록을 다시 진행해 주세요.');
        setMatches(found.length || uncertain ? found : null);
        return;
      }
      posting = true;
      setPhase('비공개 초안을 만들고 있어요…');
      const input = found.length
        ? { ...body, confirmedCityIds: found.map((city) => city.id) }
        : body;
      const { city } = await api.createCity(input, signal);
      if (request.current === controller) onCreated(city);
    } catch (error) {
      if (request.current !== controller) return;
      if (error.status === 401) return onUnauthorized(error);
      if (posting && error.status === 409) {
        setMatches(null);
        setNotice('다른 관리자가 먼저 등록했거나 후보가 변경됐어요. 새로 등록하지 않았어요.');
        try {
          const current = await api.cityDuplicates(body, signal);
          if (request.current === controller && current.length) setMatches(current);
        } catch (failure) {
          if (failure.status === 401) onUnauthorized(failure);
          else if (request.current === controller)
            setNotice('기존 도시가 변경됐어요. 연결 상태를 확인한 뒤 다시 조회해 주세요.');
        }
      } else if (posting && (!error.status || error.status >= 500 || error.status === 408)) {
        setMatches(null);
        setBeforeFailure(found.map((city) => city.id));
      } else {
        if (!posting)
          setNotice(
            '기존 도시를 확인할 수 없어 새로 등록하지 않았어요. 연결 상태를 확인해 주세요.',
          );
        else if (error.status === 422)
          setNotice(
            '국가와 도시명, 위도·경도 입력을 다시 확인해 주세요. 입력한 내용은 그대로 두었어요.',
          );
        else setNotice(error.message);
      }
    } finally {
      clearTimeout(timer);
      if (request.current === controller) {
        request.current = null;
        setPhase('');
      }
    }
  }

  function field(name, label, placeholder, maxLength) {
    const Control = name === 'tagline' ? 'textarea' : 'input';
    return (
      <label className="adm-field">
        <span>{label}</span>
        <Control
          rows={name === 'tagline' ? 2 : undefined}
          name={name}
          value={values[name]}
          placeholder={placeholder}
          onChange={change}
          maxLength={maxLength}
          aria-invalid={!!errors[name]}
          aria-describedby={errors[name] ? 'error-' + name : undefined}
        />
        {errors[name] && (
          <small id={'error-' + name} role="alert">
            {errors[name]}
          </small>
        )}
      </label>
    );
  }
  const ready = !!countries?.length;
  return (
    <form
      ref={form}
      className="adm-city-create"
      noValidate
      onSubmit={(event) => {
        event.preventDefault();
        if (ready && !matches) submit('check');
      }}
    >
      <div className="adm-page-heading">
        <div>
          <h1 tabIndex={-1}>새 도시 추가</h1>
          <p>비공개 초안으로 저장돼요. 게시하기 전에는 지도에 표시되지 않아요.</p>
        </div>
      </div>
      <section className="adm-card">
        <fieldset disabled={busy || uncertain || !ready}>
          <legend>국가와 도시명</legend>
          <p>국가를 선택하고 한글명과 영문명 중 하나 이상을 입력해 주세요.</p>
          <label className="adm-field">
            <span>국가</span>
            <select
              required
              name="countryId"
              value={values.countryId}
              onChange={change}
              aria-invalid={!!errors.countryId}
              aria-describedby={errors.countryId ? 'error-country' : undefined}
            >
              <option value="">
                {ready
                  ? '국가 선택'
                  : !countries && !loadError
                    ? '국가 목록 불러오는 중…'
                    : '선택 가능한 국가 없음'}
              </option>
              {countries?.map((country) => (
                <option key={country.id} value={country.id}>
                  {country.nameKo} · {country.nameEn}
                </option>
              ))}
            </select>
            {errors.countryId && (
              <small id="error-country" role="alert">
                {errors.countryId}
              </small>
            )}
          </label>
          <div className="adm-create-pair">
            {field('nameKo', '도시 한글명', '예: 나폴리', 150)}
            {field('nameEn', '도시 영문명', '예: Naples', 150)}
          </div>
        </fieldset>
        {loadError || countries?.length === 0 ? (
          <div className="adm-notice" role="alert">
            {loadError ||
              '먼저 국가 데이터가 등록되어야 도시를 추가할 수 있어요. 국가 등록 후 목록을 다시 불러와 주세요.'}
            <button
              type="button"
              onClick={() => {
                setCountries(null);
                setAttempt((n) => n + 1);
              }}
            >
              국가 목록 다시 불러오기
            </button>
          </div>
        ) : null}
        <fieldset disabled={busy || uncertain || !ready}>
          <legend>
            지도 위치와 소개 <span>선택</span>
          </legend>
          <p>같은 나라에 이름이 같은 도시가 있으면 위도와 경도를 입력해 주세요.</p>
          <div className="adm-create-pair adm-coordinate-pair">
            {field('latitude', '위도 (−90 ~ 90)', '예: 40.8518')}
            {field('longitude', '경도 (−180 ~ 180)', '예: 14.2681')}
          </div>
          {field('tagline', '한 줄 소개', '도시의 매력을 200자 이내로 적어 주세요.', 200)}
        </fieldset>
        {(uncertain || matches || notice) && (
          <div className="adm-create-review" ref={result} tabIndex={-1} role="status">
            {notice && <p>{notice}</p>}
            {uncertain && (
              <p>
                서버 응답을 확인하지 못했어요. 이미 만들어졌을 수 있으니 등록 결과를 먼저 확인해
                주세요.
              </p>
            )}
            {matches?.length > 0 && (
              <>
                <strong>
                  {uncertain
                    ? '목록에서 도시를 열어 등록 내용을 확인해 주세요.'
                    : step === 'duplicate'
                      ? '이름과 위치가 같은 도시가 이미 있어요. 기존 도시를 열어 주세요.'
                      : step === 'coordinates'
                        ? '같은 이름의 도시가 있어요. 다른 도시라면 위도와 경도를 입력해 주세요.'
                        : '이름이나 위치가 일치해요. 다른 도시인지 확인해 주세요.'}
                </strong>
                {matches.map((city) => (
                  <button
                    key={city.id}
                    type="button"
                    disabled={busy}
                    onClick={() => {
                      if (canLeave()) onExisting(city.id);
                    }}
                  >
                    {uncertain && !beforeFailure.includes(city.id) && '새로 조회됨 · '}
                    {[city.nameKo, city.nameEn].filter(Boolean).join(' · ')} · #{city.id} ·{' '}
                    {locationLabel(city)} ·{' '}
                    {city.visibility === 'PUBLIC'
                      ? '공개'
                      : city.visibility === 'HIDDEN'
                        ? '비공개'
                        : '준비 중'}{' '}
                    열기 →
                  </button>
                ))}
                {!uncertain && step === 'confirm' && (
                  <button type="button" disabled={busy} onClick={() => submit('separate')}>
                    {phase ||
                      (matches.some((city) => city.nameMatch)
                        ? '같은 이름의 다른 도시로 추가'
                        : '같은 위치의 다른 도시로 추가')}
                  </button>
                )}
              </>
            )}
            {uncertain && matches && matches.every((city) => beforeFailure.includes(city.id)) && (
              <>
                <p>
                  새로 등록된 도시가 조회되지 않았어요. 등록 결과를 다시 확인하거나 입력 화면으로
                  돌아가세요.
                </p>
                <button
                  type="button"
                  disabled={busy}
                  onClick={() => {
                    setBeforeFailure(null);
                    setMatches(null);
                    setNotice('');
                  }}
                >
                  입력 내용 다시 보기
                </button>
              </>
            )}
          </div>
        )}
        <div className="adm-create-actions">
          <button
            type="button"
            disabled={busy}
            onClick={() => {
              if (canLeave()) onCancel();
            }}
          >
            취소
          </button>
          {uncertain ? (
            <button
              className="adm-primary"
              type="button"
              disabled={busy}
              onClick={() => submit('check')}
            >
              {phase || '등록 결과 확인'}
            </button>
          ) : !matches ? (
            <button key="create" type="submit" className="adm-primary" disabled={busy || !ready}>
              {phase || '초안 만들고 편집하기'}
            </button>
          ) : (
            <button
              type="button"
              disabled={busy}
              onClick={(event) => {
                event.preventDefault();
                setMatches(null);
                setNotice('');
                form.current.elements[step === 'coordinates' ? 'latitude' : 'nameKo'].focus();
              }}
            >
              {step === 'coordinates' ? '위도·경도 입력' : '입력 수정'}
            </button>
          )}
        </div>
      </section>
    </form>
  );
}
