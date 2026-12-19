import React, { useEffect, useEffectEvent, useState } from 'react';
import Icon from './Icon';
import { getJson } from './publicApi';
import PublicCityGuide, { CityHeading } from './PublicCityGuide';

export default function CityDetail({
  cityId,
  showCountry,
  preview = {},
  refresh,
  onAvailable,
  onUnavailable,
}) {
  const [result, setResult] = useState(null);
  const [retry, setRetry] = useState(0);
  const available = useEffectEvent(onAvailable);
  const unavailable = useEffectEvent(onUnavailable);
  useEffect(() => {
    const controller = new AbortController();
    getJson(`/cities/${encodeURIComponent(cityId)}`, controller.signal)
      .then((data) => {
        if (controller.signal.aborted) return;
        setResult({ cityId, data });
        available(cityId);
      })
      .catch((error) => {
        if (controller.signal.aborted) return;
        if (error.status === 404) unavailable(cityId);
        else setResult({ cityId, error });
      });
    return () => controller.abort();
  }, [cityId, retry, refresh]);
  if (result?.cityId !== cityId)
    return (
      <div className="state-view" role="status">
        <span className="plane">
          <Icon name="plane" />
        </span>
        <h3>도시 정보를 불러오는 중이에요.</h3>
      </div>
    );
  if (result.error)
    return (
      <div className="state-view" role="alert">
        <h3>{result.error.message}</h3>
        <button onClick={() => setRetry((v) => v + 1)}>다시 시도</button>
      </div>
    );
  const city = result.data;
  if (city.visibility === 'PREPARING')
    return (
      <div className="state-view" role="status">
        <CityHeading city={city} showCountry={showCountry} />
        <h3>정보 준비 중</h3>
        <p>{city.message}</p>
      </div>
    );
  return <PublicCityGuide city={city} preview={preview} showCountry={showCountry} />;
}
