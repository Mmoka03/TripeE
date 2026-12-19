export const project = process.env.TRIPEE_REVIEW_PROJECT ?? 'tripee-admin-review';
if (!/^tripee-admin-review(-[a-z0-9]+)?$/.test(project))
  throw new Error('전용 검수 Compose 프로젝트 이름을 확인하세요.');
