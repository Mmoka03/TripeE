export function guideTabFromHash(hash) {
  return hash === '#safety' ? 'safety' : 'experiences';
}

export function emptySafetyMessage(reviewState) {
  if (reviewState === 'CHECKED')
    return {
      short: '검토 완료 · 게시 공지 없음',
      heading: '검토를 마쳤고, 현재 게시된 공지가 없어요',
    };
  if (reviewState === 'PARTIAL')
    return {
      short: '일부 확인 · 게시 공지 없음',
      heading: '일부 자료를 확인했고, 현재 게시된 공지가 없어요',
    };
  return { short: '안전정보 미확인', heading: '아직 확인한 안전 공지가 없어요' };
}

export function safetyPreviewConfig(kind, destination) {
  if (kind === 'simulation') return { simulation: true, exampleUrl: null };
  if (kind === 'reference' && destination) {
    try {
      const target = new URL('/?city=1#safety', destination);
      if (['http:', 'https:'].includes(target.protocol))
        return { simulation: false, exampleUrl: target.href };
    } catch {
      // 시연 주소가 없거나 잘못 설정된 환경은 일반 공개 화면을 표시함.
    }
  }
  return { simulation: false, exampleUrl: null };
}
