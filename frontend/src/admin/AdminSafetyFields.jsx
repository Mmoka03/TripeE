import React from 'react';
import { Field } from './AdminFields';
import SafetySourceEditor, { Choice, InstantField } from './SafetySourceEditor';
import { reliabilityStatuses, reviewStates, safetyLevels } from '../safetyLabels';

const kinds = { LOCAL_CAUTION: '현지 유의사항', OFFICIAL_ADVISORY: '공식 여행경보' };
const scopes = { COUNTRY_WIDE: '전국', REGION: '지역', CITY: '도시', SPECIFIC_PLACE: '특정 장소' };
const coverages = { WHOLE_CITY: '도시 전체', PART_OF_CITY: '도시 일부' };

export function safetyProblemControl(form, { field, index, sourceIndex }) {
  if (field === 'reviewState') return form.querySelector('.adm-safety-fields select');
  const item = form.querySelector(`[data-safety-index="${index}"]`);
  if (!item) return null;
  if (field === 'sources') return item.querySelector('.adm-source-picker summary');
  if (field === 'evidenceNote' || field === 'reviewAction') {
    const source = item.querySelectorAll('.adm-draft-source')[sourceIndex];
    return field === 'reviewAction'
      ? source?.querySelector('input[type="checkbox"]')
      : source?.querySelectorAll('textarea')[1];
  }
  return item.querySelector(`[name="${field}"], [data-safety-field="${field}"] :is(select, input)`);
}

export default function AdminSafetyFields({ api, form, onChange, country = false }) {
  function replace(index, patch) {
    onChange({
      ...form,
      items: form.items.map((item, i) =>
        i === index
          ? {
              ...item,
              untouched: false,
              sources: item.sources.map((s) => ({ ...s, reviewAction: 'KEEP' })),
              ...patch,
            }
          : item,
      ),
    });
  }
  function add() {
    const displayOrder = Math.max(0, ...form.items.map((i) => Number(i.displayOrder))) + 1;
    onChange({
      ...form,
      reviewState: form.reviewState === 'UNVERIFIED' ? 'PARTIAL' : form.reviewState,
      items: [
        ...form.items,
        {
          editKey: crypto.randomUUID(),
          untouched: true,
          kind: 'LOCAL_CAUTION',
          assessment: 'CAUTION',
          officialLevel: null,
          scopeType: country ? 'COUNTRY_WIDE' : 'CITY',
          originalScopeText: '',
          cityCoverage: 'WHOLE_CITY',
          cityScopeNote: '',
          title: '',
          body: '',
          displayOrder,
          effectiveFrom: null,
          effectiveUntil: null,
          reliabilityStatus: 'ACTIVE',
          sources: [],
        },
      ],
    });
  }
  return (
    <div className="adm-safety-fields">
      <p>
        대피 지시, 위험 구역 출입 통제 등 여행자가 위험에 대비해 행동해야 하는 공지를 등록해요. 정기
        점검·운영시간 변경은 도시의 일반 여행 정보에서 편집해 주세요.
      </p>
      <Choice
        label="전체 확인 상태"
        value={form.reviewState}
        options={reviewStates}
        onChange={(reviewState) => onChange({ ...form, reviewState })}
      />
      {form.items.map((item, index) => {
        const change = (key, value) => replace(index, { [key]: value });
        const official = item.kind === 'OFFICIAL_ADVISORY';
        return (
          <section
            className="adm-card"
            data-safety-index={index}
            key={item.id || item.editKey || index}
          >
            <h3>
              {index + 1}. {item.title || '새 안전정보'}
            </h3>
            <div className="adm-grid two">
              <Choice
                label="정보 종류"
                value={item.kind}
                options={kinds}
                onChange={(kind) =>
                  replace(index, {
                    kind,
                    assessment: kind === 'OFFICIAL_ADVISORY' ? 'ISSUED' : 'CAUTION',
                    officialLevel: kind === 'OFFICIAL_ADVISORY' ? 'LEVEL_1' : null,
                  })
                }
              />
              <div data-safety-field="reliabilityStatus">
                <Choice
                  label="게시 상태"
                  value={item.reliabilityStatus || 'ACTIVE'}
                  options={reliabilityStatuses}
                  onChange={(reliabilityStatus) =>
                    replace(index, {
                      reliabilityStatus,
                      conflictSummary:
                        reliabilityStatus === 'CONFLICT' ? item.conflictSummary : null,
                    })
                  }
                />
              </div>
              {official && (
                <Choice
                  label="여행경보"
                  value={item.assessment}
                  options={{ ISSUED: '발령', NOT_ISSUED: '미발령' }}
                  onChange={(assessment) =>
                    replace(index, {
                      assessment,
                      officialLevel: assessment === 'ISSUED' ? 'LEVEL_1' : null,
                    })
                  }
                />
              )}
              {item.assessment === 'ISSUED' && (
                <Choice
                  label="공식 단계"
                  value={item.officialLevel}
                  options={safetyLevels}
                  onChange={(v) => change('officialLevel', v)}
                />
              )}
              <div data-safety-field="scopeType">
                <Choice
                  label="원문 적용 범위"
                  disabled={country}
                  value={item.scopeType || ''}
                  options={{ '': '선택', ...scopes }}
                  onChange={(v) => change('scopeType', v)}
                />
              </div>
              {!country && (
                <div data-safety-field="cityCoverage">
                  <Choice
                    label="도시 적용 범위"
                    value={item.cityCoverage || ''}
                    options={{ '': '선택', ...coverages }}
                    onChange={(v) => change('cityCoverage', v)}
                  />
                </div>
              )}
            </div>
            {[
              ['title', '제목', 200],
              ['body', '여행자에게 표시할 내용', 3000],
              ['originalScopeText', '원문에 명시된 적용 지역', 4000],
              ['cityScopeNote', '여행자에게 표시할 적용 범위', 4000],
            ].map(([key, label, limit]) => (
              <Field label={label} key={key}>
                <textarea
                  name={key}
                  value={item[key] || ''}
                  maxLength={limit}
                  rows={key === 'body' ? 3 : 1}
                  onChange={(e) => change(key, e.target.value)}
                />
              </Field>
            ))}
            <div className="adm-grid two">
              <InstantField
                label="적용 시작"
                value={item.effectiveFrom}
                onChange={(v) => change('effectiveFrom', v)}
              />
              <div data-safety-field="effectiveUntil">
                <InstantField
                  label="예정 종료"
                  value={item.effectiveUntil}
                  onChange={(v) => change('effectiveUntil', v)}
                />
              </div>
              <Field label="노출 순서">
                <input
                  name="displayOrder"
                  type="number"
                  min="1"
                  value={item.displayOrder}
                  onChange={(e) => change('displayOrder', e.target.value)}
                />
              </Field>
            </div>
            {item.reliabilityStatus === 'CONFLICT' && (
              <Field label="원문별 상충 내용 (공개)">
                <textarea
                  name="conflictSummary"
                  maxLength={2000}
                  value={item.conflictSummary || ''}
                  onChange={(e) => change('conflictSummary', e.target.value)}
                />
              </Field>
            )}
            <Field label="비공식 출처 예외 승인 사유 (관리자용)">
              <textarea
                name="exceptionReason"
                maxLength={2000}
                value={item.exceptionReason || ''}
                onChange={(e) => change('exceptionReason', e.target.value)}
              />
            </Field>
            <SafetySourceEditor
              api={api}
              sources={item.sources}
              onChange={(sources) => replace(index, { sources })}
              rechecking={item.reliabilityStatus === 'RECHECKING'}
            />
            <button
              type="button"
              onClick={(event) => {
                const section = event.currentTarget.closest('[data-safety-index]');
                const registering = section.querySelector('.adm-source-picker fieldset');
                if (
                  (!item.untouched || registering) &&
                  !window.confirm(
                    `${index + 1}번 안전정보 항목을 제외할까요? 이 항목에 입력한 문안과 출처 연결이 사라져요.`,
                  )
                )
                  return;
                const next = section.nextElementSibling;
                const target = next.matches('button') ? next : next.querySelector('select');
                onChange({ ...form, items: form.items.filter((_, i) => i !== index) });
                target?.focus();
              }}
            >
              항목 제외
            </button>
          </section>
        );
      })}
      <button type="button" onClick={add}>
        안전정보 항목 추가
      </button>
    </div>
  );
}
