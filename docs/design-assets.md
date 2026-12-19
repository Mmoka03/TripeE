# 디자인 자산 출처

소개 페이지와 지도에 사용한 파일, 저작자, 이용 조건을 기록함. 화면에서 표시하는 출처와 가공 내역은 [소개 페이지 하단](../frontend/public/design/index.html#credits)에서 관리함.

## 대표 경험 삽화

직접 그린 SVG는 [공통 원본과 검색 목록](../frontend/public/illustrations/)에서 관리함. 도시를 추가할 때는 [선정·제작·검수 기준](experience-illustrations.md)에 따라 기존 코드를 먼저 찾음.

## 사진과 영상

도시 상세에 사진을 등록할 때는 [사진 게시 기준](city-detail-policy.md)을 적용함. 아래 목록은 기존 파일의 출처 기록임.

나폴리·베이징의 소개 사진과 공통 지구 이미지는 `frontend/public/design/`에 있음. 도시별 이미지·대체 텍스트·출처 연결은 [도시 예제 데이터](../frontend/public/design/city-examples-data.js)에서 함께 수정함. 소개 사진은 화면 비율에 맞춰 크롭하고 명암을 조정함.

교토 사진 두 장은 개발 데이터 등록용으로 [tools/dev-data/media/](../tools/dev-data/media/)에 보관함. 교토 상세는 공개 API에서 권리 확인과 차단 상태를 검사한 사진만 표시함. 소개 페이지의 교토 예제에는 직접 그린 [도리이](../frontend/public/illustrations/TORII.svg)와 [대나무숲](../frontend/public/illustrations/BAMBOO.svg) 삽화를 사용하고, 지도 묶음 카드는 공통 지구 이미지를 사용함.

| 파일                 | 작품과 저작자                                                             | 이용 조건·원문                                                                                                                               |
| -------------------- | ------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------- |
| `kyoto.jpg`          | Arashiyama Togetsukyo-bridge · Tomomarusan                                | [작품](https://commons.wikimedia.org/wiki/File:Arashiyama_Togetsukyo-bridge.jpg) · [CC BY 2.5](https://creativecommons.org/licenses/by/2.5/) |
| `kyoto-bamboo.jpg`   | Bamboo forest Kyoto · lb0104672                                           | [CC0 1.0](https://commons.wikimedia.org/wiki/File:Bamboo_forest_Kyoto.jpg)                                                                   |
| `naples.jpg`         | Napoli Posillipo · Francesco Russo · 2006년                               | [작가의 Public domain 공개](https://commons.wikimedia.org/wiki/File:Napoli_Posillipo.jpg)                                                    |
| `naples-castle.jpg`  | Castel del'Ovo Naples · Jebulon · 2015년                                  | [CC0 1.0](https://commons.wikimedia.org/wiki/File:Castel_del%27Ovo_Naples.jpg)                                                               |
| `beijing.jpg`        | Temple of Heaven Bejing · Hermann Luyken · 2014년                         | [CC0 1.0](https://commons.wikimedia.org/wiki/File:2014.09.29.165903_Temple_of_Heaven_Bejing.jpg)                                             |
| `beijing-palace.jpg` | Ornaments Sumeru Lingjing Summer Palace Beijing · Hermann Luyken · 2014년 | [CC0 1.0](https://commons.wikimedia.org/wiki/File:2014.08.27.125220_Ornaments_Sumeru_Lingjing_Summer_Palace_Beijing.jpg)                     |

`earth-night-2016.mp4`와 `earth-night-2016.jpg`는 NASA's Goddard Space Flight Center의 *Black Marble 2016 (Rotating Globe)*에서 가져왔음. 2016년 Suomi NPP 관측자료이며 화면에 관측 연도와 출처를 표시함. [NASA 원본](https://svs.gsfc.nasa.gov/30878/) · [NASA 미디어 이용 지침](https://www.nasa.gov/nasa-brand-center/images-and-media/)

## 지도와 시연 좌표

- 지도 하단에 © OpenMapTiles와 © OpenStreetMap의 출처 링크를 유지함. OpenFreeMap의 제공처 정보와 기타 출처는 소개 페이지에서 확인할 수 있음. [OpenFreeMap 표기 안내](https://openfreemap.org/#attribution) · [OpenStreetMap 표기 지침](https://osmfoundation.org/wiki/Licence/Attribution_Guidelines)
- 오사카·오쓰의 시연 좌표는 GeoNames에서 가져왔음. 추가 도시 240개는 Natural Earth의 도시명과 좌표를 사용해 밀집된 핀을 검수하는 자료임. [GeoNames](https://www.geonames.org/) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) · [Natural Earth 원본](https://github.com/nvkelso/natural-earth-vector/blob/master/geojson/ne_110m_populated_places.geojson) · [이용 조건](https://www.naturalearthdata.com/about/terms-of-use/)
- 티켓형 표식은 프로젝트 CSS로 구성함. 묶음 표현과 선택 후 상세 노출 방식은 [Mapbox 예제](https://docs.mapbox.com/mapbox-gl-js/example/cluster-html/)와 [Google Maps 예제](https://developers.google.com/maps/documentation/javascript/examples/advanced-markers-html)를 참고함.

## 글꼴·아이콘·모션

- 웹 글꼴은 Pretendard 1.3.9를 저장소에서 제공함. Figma의 사용자 화면 21개에도 Pretendard Variable을 적용했음. [글꼴 원본](https://github.com/orioncactus/pretendard) · [포함된 라이선스](../frontend/public/design/Pretendard-LICENSE.txt)
- 컬러·단색 로고는 프로젝트에서 직접 만든 SVG임. [컬러 로고](../frontend/public/brand/tripee-mark.svg) · [단색 로고](../frontend/public/brand/tripee-mark-mono.svg)
- 소개 페이지는 GSAP·ScrollTrigger 3.13.0을 사용함. 저장소에 포함한 배포 파일의 저작권·라이선스 헤더를 유지함. 접힌 지도가 펼쳐지는 장면은 SEED, Apple, Lenis의 화면 전환을 참고함. [GSAP 이용 조건](https://gsap.com/standard-license/) · [SEED](https://seed-design.io/) · [Apple](https://www.apple.com/airpods-pro/) · [Lenis](https://lenis.dev/)

## 와이어프레임

PC·모바일·작은 화면의 디자인 원본은 Figma의 `사용자 화면 · 검수용` 페이지에 있음. 로컬에서는 `/wireframe/index.html`로 확인함. 화면을 다시 가져올 때는 기존 프레임 옆에 복사본이 생김. 320×568 시안에서는 목록 패널 뒤의 지도 라벨과 묶음 숫자 4가 오른쪽 화면 밖으로 나가는 배치가 남아 있음. [Figma 디자인](https://www.figma.com/design/j8BgA2aE2QQoOxHm9QMZMN) · [로컬 원본](../frontend/public/wireframe/frames.js) · [가져오기 도구](../tools/README.md)
