import React, { useEffect, useState } from 'react';
import Icon from './Icon';
import { getJson } from './publicApi';
import PublicCityGuide, { CityHeading } from './PublicCityGuide';

export default function CityDetail({ cityId, showCountry, preview = {} }) {
  const [result, setResult] = useState(null);
  const [retry, setRetry] = useState(0);
  useEffect(() => {
    const controller = new AbortController();
    setResult(null);
    getJson(`/cities/${encodeURIComponent(cityId)}`, controller.signal)
      .then((data) => {
        if (!controller.signal.aborted) setResult({ cityId, data });
      })
      .catch((error) => {
        if (!controller.signal.aborted) setResult({ cityId, error });
      });
    return () => controller.abort();
  }, [cityId, retry]);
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
