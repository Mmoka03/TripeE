// 해시가 없는 구형 자산만 원문으로 대조함. 같은 원문에도 다른 파일이 있을 수 있음.
export function selectKyotoPhotoId(photo, assets, expectedId) {
  const matches = assets.filter((asset) =>
    asset.originalSha256 === null
      ? asset.sourceUrl === photo.sourceUrl
      : asset.originalSha256 === photo.sha256,
  );
  if (matches.some((asset) => asset.blockedAt))
    throw Error(
      '차단된 교토 사진이 있어 자동 등록을 중단함. 관리자가 권리 재검수와 재공개를 확인해야 함.',
    );

  const selected =
    expectedId === undefined
      ? matches.find((asset) => asset.rightsCheckedAt)
      : matches.find((asset) => asset.id === expectedId);
  if (expectedId !== undefined && !selected)
    throw Error('선택한 교토 사진이 변경되거나 사라져 게시를 중단함.');
  if (matches.length && !selected?.rightsCheckedAt)
    throw Error('교토 사진의 권리 확인이 필요해 자동 등록을 중단함.');
  return selected?.id ?? null;
}
