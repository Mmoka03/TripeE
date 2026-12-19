# 관리자 초안 재저장 시 항목 수에 따른 SQL 실행 비용

[백엔드 성능 목록](README.md) · 2026-12-17 · [리팩토링 검토](../../review/admin/2026-12-17-admin-refactoring.md)

**사진 연결 100건 또는 출처 없는 기존 콘텐츠 100건을 각각 재저장할 때 평균 211회의 SQL이 실행되었다.** 두 실험에서 해당 항목에 대한 반복 질의가 각각 200회였다. 아래 결과는 현행 구현의 기준값이며 변경 전후의 개선율은 산출하지 않았다.

## 1. 적용 시점 및 담당 범위

2026-12-17 `codex/feature-admin-improvements`의 미커밋 작업 트리에서 [DraftService.replace](../../../backend/src/main/java/com/tripee/backend/service/admin/DraftService.java#L137)를 측정하였다. 관리자 한 명이 편집권을 보유한 도시 한 곳에서 동일 초안을 반복 저장하였다. 사진은 등록된 자산의 연결 정보만 처리하였다. 파일 업로드, HTTP 전송 및 안전정보 저장은 제외하였다.

## 2. 추진 배경 및 문제점

[기존 실험](2026-12-16-admin-performance.md)은 단일 항목의 출처 수를 변경하였다. 이번 측정은 출처를 0건으로 고정하고 사진 또는 콘텐츠 자체의 수를 변경하였다. 두 실험의 100건은 서로 다른 입력 단위이다.

## 3. 구현 내역 및 처리 절차

1. [편집권 서비스](../../../backend/src/main/java/com/tripee/backend/service/admin/EditLockService.java#L130)가 도시 행 잠금을 획득한다. 서비스는 변경 전 초안을 조회하여 ETag를 검사한다.
2. [DraftContentStore.replace](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftContentStore.java#L22)는 사진별 소속을 확인하고 기존 연결을 삭제한 뒤 각 연결을 다시 삽입한다. 기존 콘텐츠는 변경 여부와 관계없이 항목별 UPDATE와 출처 연결 DELETE를 실행한다. 출처가 없는 경우에도 DELETE가 발생한다.
3. [DraftRepository.replace](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftRepository.java#L113)가 변경 후 상세를 조회하여 감사 이력에 저장한다. [서비스 반환부](../../../backend/src/main/java/com/tripee/backend/service/admin/DraftService.java#L150)는 응답을 생성하기 위해 같은 상세를 다시 조회한다.

## 4. 시간·공간 복잡도 및 처리 비용

사진 수 P, 기존 콘텐츠 수 M, 요청에서 유지하는 기존 콘텐츠 수 N, 상세 JSON 크기 B를 기준으로 한다.

- 사진별 검증과 삽입의 SQL 실행 수는 2P이다. 기존 콘텐츠의 갱신과 출처 연결 삭제는 2N회이다. 호출을 일괄 처리해도 DB에서 처리하는 행 수와 JSON 전송량은 입력 규모에 따라 증가한다.
- [기존 ID 검사](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftContentStore.java#L39)에서 목록의 `contains`를 호출하고 [이전 항목 검색](../../../backend/src/main/java/com/tripee/backend/repository/admin/DraftContentStore.java#L75)에서 기존 배열을 반복 순회한다. 두 단계의 시간 상한은 O(M × N)이다. M=N=100인 경우 두 번째 루프만 10,000개 항목을 대조한다. ID별 맵을 구성하면 평균 O(M + N) 시간과 O(M) 보조 공간으로 대조할 수 있다. 이 수치는 코드 분석 결과이다.
- 상세 JSON의 반환 및 파싱은 조회당 O(B)의 자료를 처리한다. 중복 조회를 제거하면 한 번의 결과 전송과 파싱을 생략할 수 있다. 최대 힙 감소량은 측정하지 않았다.

## 5. 성능 평가 및 한계

SQL은 저장 1회당 평균 호출 수이며, 상세 조회와 반복 SQL은 전체 SQL에 포함된다. 반복 SQL 열은 사진의 소속 확인·연결 삽입 또는 콘텐츠 갱신·출처 연결 삭제만 집계하였다.

| 단독 변경 조건 | 전체 SQL | 상세 조회 |  반복 SQL | 중앙값(ms) | p95(ms) |
| -------------- | -------: | --------: | --------: | ---------: | ------: |
| 빈 초안        |       11 |         3 |         0 |       3.94 |    6.65 |
| 태그 1건       |       13 |         3 | 해당 없음 |       3.26 |    4.32 |
| 사진 1건       |       13 |         3 |         2 |       2.96 |    3.68 |
| 사진 10건      |       31 |         3 |        20 |       5.15 |    5.82 |
| 사진 100건     |      211 |         3 |       200 |      29.70 |   33.17 |
| 콘텐츠 1건     |       13 |         3 |         2 |       2.18 |    2.87 |
| 콘텐츠 10건    |       31 |         3 |        20 |       4.35 |    7.27 |
| 콘텐츠 100건   |      211 |         3 |       200 |      26.75 |   30.36 |

**재현 검사** — 부록의 명령으로 새 격리 컨테이너에서 8개 조건을 다시 실행하였다. 전체 SQL, 상세 조회 및 항목별 반복 호출 수가 첫 실행과 모두 일치하였다. 사진 100건의 중앙값은 29.62ms, p95는 32.13ms였으며 콘텐츠 100건은 각각 25.65ms, 27.22ms였다.

각 100건 조건에서 반복 SQL은 200/211로 약 94.8%이다. 이는 호출 수의 비중이다. SQL별 실행 시간과 잠금 대기 시간은 분리 측정하지 않았다. 빈 초안보다 1건 조건이 빠른 결과도 있어 소규모 구간의 시간 차이를 일반화하기 어렵다.

## 6. 검증 방법 및 결과

Mac arm64, JDK 21, [격리 PostgreSQL 18.6](../../../backend/src/test/java/com/tripee/backend/PostgresIntegrationTestBase.java#L25)에서 임시 매개변수 테스트 8건이 모두 통과하였다. 정규 테스트 수에는 포함하지 않는다.

1. 조건마다 새 도시와 편집 세션을 생성하였다. 국문명·영문명·좌표를 동일하게 유지하고 태그, 사진, 콘텐츠 중 하나만 설정하였다. 사진은 메타데이터만 등록하고 콘텐츠는 제목과 본문이 동일한 EXPERIENCE를 순서별로 생성하였다.
2. 최초 저장으로 발급된 콘텐츠 ID를 재사용하고, 이후에는 매번 반환된 ETag를 적용하였다. 5회 예비 실행 후 20회 순차 측정하였다. 각 저장 결과의 태그·사진·콘텐츠 배열이 최초 응답과 일치하는지 검사하였다.
3. 서비스 호출 전후의 `System.nanoTime()` 차이를 정렬하여 10·11번째 값의 평균을 중앙값으로, 19번째 값을 p95로 계산하였다. 응답 배열 검증은 시간 측정에서 제외하였다.
4. `pg_stat_statements`에서 앱 계정의 최상위 SELECT·INSERT·UPDATE·DELETE·SET CONSTRAINTS 호출 수 차이를 20으로 나누었다. 통계 조회 자체는 제외하였다. 상세 SQL은 `JOIN admin_account updater`를 포함하는 문장으로 구분하였다.

### 재현 절차

저장소 루트에서 Docker와 Gradle 캐시를 준비한 후 아래 명령을 실행한다. 부록은 이번 검토에서 사용한 임시 측정 코드이다. 아래 절차는 임시 경로에 테스트와 빌드 결과를 생성하며 기존 검수 DB와 정규 테스트 결과를 사용하지 않는다.

````sh
set -e
report=docs/backend/performance/draft-item-count-baseline.md
probe=$(mktemp -d /private/tmp/tripee-cost.XXXXXXXX)
mkdir -p "$probe/src"
sed -n '/^```java$/,/^```$/p' "$report" | sed '1d;$d' > "$probe/src/DraftCostProbePostgresTest.java"
sed -n '/^```groovy$/,/^```$/p' "$report" | sed '1d;$d' > "$probe/review.gradle"
(cd backend && ./gradlew -DprobeRoot="$probe" -I "$probe/review.gradle" investigateAdmin --offline --no-daemon)
grep 'COST ' "$probe"/xml/*.xml
````

## 7. 후속 검증 계획

변경 후 각 조건에서 SQL 횟수와 반환 데이터를 재검사한다. 시간 기준의 고정 임계값 대신 상세 조회 횟수, 사진 검증·삽입 횟수 및 기존 출처 확인 기록 보존 여부를 회귀 검사로 관리한다. 복수 콘텐츠와 복수 출처의 조합은 별도 실험으로 분리한다.

<details>
<summary>부록 · 격리 측정 코드 및 Gradle 설정</summary>

```java
package com.tripee.backend.admin;

import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.service.admin.AdminSession;
import com.tripee.backend.service.admin.DraftService;
import com.tripee.backend.service.admin.EditLockService;
import java.time.Instant;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("postgres")
@Tag("integration")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfSystemProperty(named = "tripee.testcontainers", matches = "true")
class DraftCostProbePostgresTest extends PostgresIntegrationTestBase {
  @Autowired AdminCityRepository cities;
  @Autowired DraftService drafts;
  @Autowired EditLockService locks;
  @Autowired JdbcClient jdbc;
  @Autowired ObjectMapper json;

  private final MockHttpSession session = new MockHttpSession();
  private long city;
  private String token, version;
  private ObjectNode input;

  @Autowired com.tripee.backend.repository.admin.PhotoRepository photos;

  private long[] stats() {
    return jdbc.sql("""
    SELECT sum(calls),coalesce(sum(calls) filter(where query ilike '%JOIN admin_account updater%'),0),
      coalesce(sum(calls) filter(where query ilike 'SELECT EXISTS%FROM photo_asset%' or query ilike 'INSERT INTO revision_photo%'),0),
      coalesce(sum(calls) filter(where query ilike 'UPDATE content_item%' or query ilike 'DELETE FROM content_source%'),0)
    FROM public.pg_stat_statements WHERE userid=current_user::regrole AND toplevel
    AND query NOT ILIKE '%pg_stat_statements%' AND query ~* '^(SELECT|INSERT|UPDATE|DELETE|SET CONSTRAINTS)'
    """).query((rs,n)->new long[]{rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getLong(4)}).single();
  }
  @ParameterizedTest
  @CsvSource({"empty,0","tag,1","photo,1","photo,10","photo,100","content,1","content,10","content,100"})
  void cost(String kind, int n) {
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("1","A",Instant.now()));
    city=cities.create(1,1,null,null,null,null,null)[0];
    token=locks.acquire(city,1,UUID.randomUUID(),session).leaseToken();
    version=drafts.find(city,1,token,session).version();
    input=(ObjectNode)json.readTree("""
      {"nameKo":"교토","nameEn":"Kyoto","coordinates":{"latitude":35,"longitude":135},"tagline":null,"tagIds":[],"photos":[],"contentItems":[],"safetyDraft":null}
      """);
    for(int i=0;i<n;i++){
      if(kind.equals("tag"))input.putArray("tagIds").add("1");
      if(kind.equals("photo")){
        String id=photos.insert(city,"probe-"+city+"-"+i+".png","https://example.org/a",null,"CC0",null,null,true).id();
        ((tools.jackson.databind.node.ArrayNode) input.get("photos")).addObject().put("photoAssetId",id).put("displayOrder",i+1).putNull("altText").putNull("caption");
      }
      if(kind.equals("content")){
        ((tools.jackson.databind.node.ArrayNode) input.get("contentItems")).addObject().putNull("id").put("kind","EXPERIENCE").put("title","제목").put("body","본문").put("displayOrder",i+1).put("isSelected",true).putArray("sources");
      }
    }
    var first = save();
    if (kind.equals("content")) {
      for (int i = 0; i < n; i++) {
        ((ObjectNode) input.get("contentItems").get(i)).set("id", first.get("contentItems").get(i).get("id"));
      }
    }
    for (int i = 0; i < 5; i++) save();
    long[] before = stats();
    long[] times = new long[20];
    for (int i = 0; i < times.length; i++) {
      long t = System.nanoTime();
      var result = save();
      times[i] = System.nanoTime() - t;
      for (String key : new String[]{"tagIds", "photos", "contentItems"}) {
        assertThat(result.get(key)).isEqualTo(first.get(key));
      }
    }
    long[] after = stats();
    Arrays.sort(times);
    System.out.printf(Locale.ROOT,
        "COST %s %d SQL=%.2f detail=%.2f photo=%.2f content=%.2f p50=%.2f p95=%.2f%n",
        kind, n, (after[0]-before[0])/20., (after[1]-before[1])/20.,
        (after[2]-before[2])/20., (after[3]-before[3])/20.,
        (times[9]+times[10])/2e6, times[18]/1e6);
    locks.releaseSession(session);
  }

  private tools.jackson.databind.JsonNode save() {
    var result = drafts.replace(city, 1, token, version, input, session);
    version = result.version();
    return result.value();
  }
}

```

```groovy
def probeRoot = System.getProperty('probeRoot')
allprojects {
  plugins.withId('java') {
    sourceSets.test.java.srcDir(probeRoot + '/src')
    tasks.register('investigateAdmin', Test) {
      testClassesDirs = sourceSets.test.output.classesDirs
      classpath = sourceSets.test.runtimeClasspath
      useJUnitPlatform { includeTags 'postgres' }
      filter { includeTestsMatching '*DraftCostProbePostgresTest' }
      systemProperty 'tripee.testcontainers', 'true'
      environment 'TRIPEE_TEST_ISOLATED_DB', 'true'
      environment 'TRIPEE_TEST_CITY_ID', '1'
      reports.junitXml.outputLocation = file(probeRoot + '/xml')
      reports.html.outputLocation = file(probeRoot + '/html')
    }
  }
}
allprojects { layout.buildDirectory.set(file(probeRoot + '/build')) }

```

</details>
