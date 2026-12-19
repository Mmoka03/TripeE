# 프론트엔드

React + Vite로 사용자 지도와 관리자 화면을 구현함. 실행·검증 명령은 [루트 README](../README.md)에 정리했음.

## 화면별 진입점

- `/`에서는 공개 도시를 검색하고 지도 핀에서 상세를 엶. `src/App.jsx`가 화면 상태를 관리하고 `src/publicApi.js`가 API 응답을 지도와 상세에 맞게 변환함.
- `/admin`에서는 개발 DB 계정으로 로그인해 도시 조회, 초안 저장, 게시를 수행함. 진입점은 `src/admin/AdminApiApp.jsx`임. [관리자 사용 흐름과 검수](../docs/admin-implementation-v1.md)
- `/?demo=1`에서는 시연 데이터로 오사카·오쓰의 핀 겹침과 상세 로딩·오류를 검수함. `/admin?demo=1`에서는 A/B 편집을 시연함. `src/admin/demoService.js`가 브라우저 저장소를 사용하며 사진 원본 미리보기는 새로고침 시 사라짐.

## 지도 설정

`src/MapView.jsx`에서 MapLibre GL JS를 초기화함. 기본 스타일은 OpenFreeMap Positron이며 `.env.example`을 `.env.local`로 복사해 `VITE_MAP_STYLE_URL`을 바꿀 수 있음. 브라우저가 제공처에 직접 요청하므로 인터넷 연결이 필요함. 제공처 변경 시 지도 출처 표기와 이용 조건을 확인함. [지도와 디자인 자산 출처](../docs/design-assets.md)

기본 지명을 숨기고 대륙명과 도시 핀을 표시함. 가까운 핀은 화면상의 픽셀 거리로 묶음. 상세 패널을 여닫으면 지도 위치가 유지되고 검색 결과를 선택하면 해당 위치로 이동함. 국가 검색은 정의된 국가별 경계를 우선 사용하고, 경계가 없으면 조회한 도시 좌표로 범위를 계산함. 운영 제공처의 요금·요청 제한과 실제 모바일 기기 성능은 배포 전에 확인할 항목임.
