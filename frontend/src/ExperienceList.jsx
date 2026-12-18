import React, { useState } from 'react';
import { artworkUrl, experienceArt } from './experienceArt';
import './experiences.css';

// 초안 미리보기와 공개 상세가 같은 표시 정책을 사용함.
export default function ExperienceList({ items, preview = false }) {
  if (!items.length) return null;
  const key = JSON.stringify(items.map((item) => [item.id, item.illustrationCode]));
  return <Rows key={key} items={items} preview={preview} />;
}

function Rows({ items, preview }) {
  const { complete } = experienceArt(items);
  const [states, setStates] = useState(() => items.map(() => 'loading'));
  const failed = states.includes('failed');
  const visible = complete && states.every((value) => value === 'ready' || value === 'retried');
  function update(index, value) {
    setStates((previous) => previous.map((status, i) => (i === index ? value : status)));
  }
  return (
    <>
      {preview && (!complete || failed) && (
        <p className="adm-hint" role="status">
          {failed ? '다시 시도해도 불러오지 못한 삽화가 있어요.' : '지정하지 않은 삽화가 있어요.'}{' '}
          대표 경험은 모두 글로 표시돼요.
        </p>
      )}
      <div className="experience-list" data-illustrated={visible}>
        {items.map((item, index) => {
          const retry = states[index] === 'retry' || states[index] === 'retried';
          return (
            <article key={item.id}>
              {complete && !failed && (
                <img
                  alt=""
                  width="48"
                  height="48"
                  hidden={!visible}
                  src={artworkUrl(item.illustrationCode, retry)}
                  onLoad={() => update(index, retry ? 'retried' : 'ready')}
                  onError={() => update(index, retry ? 'failed' : 'retry')}
                />
              )}
              <div>
                <h4>{item.title}</h4>
                <p>{item.body}</p>
              </div>
            </article>
          );
        })}
      </div>
    </>
  );
}
