package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.CityId;
import com.tripee.backend.model.admin.CityModels.City;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.repository.admin.AdminCityRepository;
import jakarta.servlet.http.HttpSession;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 도시와 최초 초안을 등록하고 편집권과 버전 검사를 거쳐 공개 상태 변경 및 삭제를 처리함. */
@Service
@Profile("postgres")
public class AdminCityService {
  private final AdminCityRepository cities;
  private final CursorCodec cursors;
  private final EditLockService locks;

  /**
   * 도시 관리 작업의 저장소와 편집권 검사, 목록 커서 변환을 구성함.
   *
   * @param cities 도시 상태와 최초 초안을 관리하는 저장소
   * @param json 커서 직렬화와 역직렬화에 사용할 매퍼
   * @param locks 편집권 확인과 도시별 작업을 조율하는 서비스
   */
  public AdminCityService(AdminCityRepository cities, ObjectMapper json, EditLockService locks) {
    this.cities = cities;
    this.cursors = new CursorCodec(json);
    this.locks = locks;
  }

  /**
   * 준비 중으로 전환할 때 표시할 버전이 있는지 확인하고 실제 상태가 달라질 때만 변경을 기록함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param visibility 전환할 상태로 {@code HIDDEN} 또는 {@code PREPARING}을 허용함
   * @param token 현재 편집 창이 받은 {@code X-Edit-Lock-Token} 원문
   * @param ifMatch 도시 관리 상태 조회에서 받은 강한 ETag
   * @param actorId 로그인한 관리자 ID
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @return 변경 후의 도시 정보와 도시 ETag, 같은 상태를 요청하면 현재 값
   * @throws ApiException 편집권이나 버전이 유효하지 않거나 전환 조건을 충족하지 못한 경우
   */
  public Versioned<City> changeVisibility(String cityId, String visibility, String token, String ifMatch,
                                          long actorId, HttpSession session) {
    if (visibility == null || !List.of("HIDDEN", "PREPARING").contains(visibility)) {
      throw ApiException.validation("/visibility", "변경할 도시 상태를 확인해 주세요.");
    }
    long id = CityId.parse(cityId);
    return locks.withLease(id, actorId, token, session, () -> {
      City before = requireMatchingCity(id, ifMatch);
      // 준비 중인 도시도 지도에 표시하므로 이름과 좌표가 있는 버전이 필요함.
      if ("PREPARING".equals(visibility) && !cities.hasDisplayableRevision(id)) {
        throw new ApiException(HttpStatus.CONFLICT, "PREPARING_REQUIRES_REVISION", "이름과 좌표가 필요합니다.");
      }
      if (!visibility.equals(before.visibility())) cities.changeVisibility(id, actorId, visibility, before);
      return findById(id);
    });
  }

  /**
   * 도시와 감사 이력 변경을 같은 트랜잭션에서 처리하고 커밋이 끝난 뒤 세션의 편집권을 정리함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param token 현재 편집 창이 받은 {@code X-Edit-Lock-Token} 원문
   * @param ifMatch 도시 관리 상태 조회에서 받은 강한 ETag
   * @param actorId 로그인한 관리자 ID
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @throws ApiException 삭제 대상이 없거나 편집권 또는 확인한 도시 버전이 달라진 경우
   */
  public void delete(String cityId, String token, String ifMatch, long actorId,
                     HttpSession session) {
    long id = CityId.parse(cityId);
    locks.withLease(id, actorId, token, session, () -> {
      requireMatchingCity(id, ifMatch);
      // 도시 행을 잠근 상태에서 삭제와 감사 기록을 처리해야 다른 요청의 변경이 중간에 섞이지 않음.
      cities.delete(id, actorId);
      locks.forgetAfterCommit(id, session);
      return null;
    });
  }

  /**
   * 필수 키와 국가 ID, 이름과 좌표 등의 입력 범위를 검사하고 도시와 첫 초안을 하나의 트랜잭션으로 만듦.
   *
   * @param input 국가 ID, 한글·영문명, 좌표, 소개 문구를 담은 등록 요청
   * @param actorId 로그인한 관리자 ID
   * @return 비공개로 생성한 도시와 첫 초안 ID
   * @throws ApiException 국가 ID, 문구 또는 좌표의 형식이나 범위가 잘못된 경우
   */
  @Transactional
  public Created create(JsonNode input, long actorId) {
    Set<String> fields = Set.of("countryId", "nameKo", "nameEn", "coordinates", "tagline");
    if (!input.isObject() || input.size() != fields.size()
        || fields.stream().anyMatch(field -> !input.has(field))
        || !input.get("countryId").isString()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "도시 입력을 확인해 주세요.");
    }
    long countryId;
    try {
      String value = input.get("countryId").asString();
      if (!value.matches("[1-9][0-9]{0,18}")) throw new NumberFormatException();
      countryId = Long.parseLong(value);
    } catch (NumberFormatException invalid) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "국가 ID를 확인해 주세요.");
    }
    String nameKo = optionalText(input.get("nameKo"), 150, "/nameKo");
    String nameEn = optionalText(input.get("nameEn"), 150, "/nameEn");
    String tagline = optionalText(input.get("tagline"), 200, "/tagline");
    BigDecimal latitude = null;
    BigDecimal longitude = null;
    JsonNode coordinates = input.get("coordinates");
    if (!coordinates.isNull()) {
      if (!coordinates.isObject() || coordinates.size() != 2 || !coordinates.has("latitude")
          || !coordinates.has("longitude") || !coordinates.get("latitude").isNumber()
          || !coordinates.get("longitude").isNumber()) {
        throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "좌표를 확인해 주세요.");
      }
      latitude = coordinates.get("latitude").decimalValue();
      longitude = coordinates.get("longitude").decimalValue();
      if (latitude.compareTo(BigDecimal.valueOf(-90)) < 0 || latitude.compareTo(BigDecimal.valueOf(90)) > 0
          || longitude.compareTo(BigDecimal.valueOf(-180)) < 0 || longitude.compareTo(BigDecimal.valueOf(180)) > 0) {
        throw ApiException.validation(latitude.abs().compareTo(BigDecimal.valueOf(90)) > 0
            ? "/coordinates/latitude" : "/coordinates/longitude", "좌표 범위를 확인해 주세요.");
      }
    }
    AdminCityRepository.CreatedCityIds created = cities.create(
        countryId, actorId, nameKo, nameEn, tagline, latitude, longitude);
    City city = findById(created.cityId()).value();
    return new Created(city, Long.toString(created.draftRevisionId()));
  }

  /**
   * 값이 있으면 공백 문자열을 거부하고 유니코드 코드 포인트 단위로 길이를 검사함.
   *
   * @param value 문구 또는 명시적인 JSON null
   * @param maxLength 허용할 유니코드 코드 포인트 수
   * @param path 위반한 입력을 가리키는 JSON Pointer
   * @return 검증한 원문, JSON null이면 {@code null}
   */
  private static String optionalText(JsonNode value, int maxLength, String path) {
    if (value.isNull()) return null;
    if (!value.isString() || value.asString().isBlank()
        || value.asString().codePointCount(0, value.asString().length()) > maxLength) {
      throw ApiException.validation(path, "입력 값을 확인해 주세요.");
    }
    return value.asString();
  }

  /**
   * 검색어와 공개 상태가 같은 커서만 허용하고 다음 결과가 있으면 마지막 도시 ID를 커서에 담음.
   *
   * @param cursor 이전 응답의 다음 페이지 커서, 최초 조회 시 {@code null}
   * @param limit 페이지당 결과 수로 1~100까지 허용함
   * @param q 선택 검색어로 최대 100자까지 허용함
   * @param visibility 공개 상태 필터, 지정하지 않으면 {@code null}
   * @return 조건에 맞는 도시 목록과 뒤에 결과가 남아 있을 때만 발급한 커서
   * @throws ApiException 조회 범위가 잘못됐거나 커서와 검색 조건이 일치하지 않는 경우
   */
  public Page list(String cursor, int limit, String q, String visibility) {
    if (limit < 1 || limit > 100 || (q != null && q.codePointCount(0, q.length()) > 100)
        || (visibility != null && !List.of("HIDDEN", "PREPARING", "PUBLIC").contains(visibility))) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", "조회 조건을 확인해 주세요.");
    }
    String query = q == null ? "" : q.strip();
    String state = visibility == null ? "" : visibility;
    Long before = null;
    if (cursor != null) {
      try {
        Cursor decoded = cursors.decode(cursor, Cursor.class);
        if (!decoded.query().equals(query) || !decoded.visibility().equals(state) || decoded.before() <= 0) {
          throw new IllegalArgumentException();
        }
        before = decoded.before();
      } catch (RuntimeException invalid) {
        throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", "커서를 확인해 주세요.");
      }
    }
    List<City> results = cities.list(before, state, query, limit);
    boolean hasNext = results.size() > limit;
    List<City> items = hasNext ? results.subList(0, limit) : results;
    String next = hasNext
        ? cursors.encode(new Cursor(Long.parseLong(items.getLast().id()), query, state))
        : null;
    return new Page(items, next);
  }

  /**
   * 도시 ID를 검증하고 관리자용 도시 정보와 조건부 요청에 쓸 버전을 조회함.
   *
   * @param cityId 처리 대상 도시 ID
   * @return 도시의 관리 상태와 조건부 변경용 ETag
   */
  public Versioned<City> find(String cityId) {
    return findById(CityId.parse(cityId));
  }

  /**
   * 강한 ETag가 현재 도시 버전과 일치할 때만 변경 전 상태를 반환함.
   *
   * @param id 행 잠금을 획득한 도시 ID
   * @param ifMatch 도시 관리 상태 조회에서 받은 강한 ETag
   * @return 요청한 버전과 일치하는 변경 전 도시
   * @throws ApiException 조건 헤더가 누락되거나 형식 또는 버전이 일치하지 않는 경우
   */
  private City requireMatchingCity(long id, String ifMatch) {
    Versioned<City> current = findById(id);
    String supplied = IfMatch.requireStrong(ifMatch);
    if (!current.version().equals(supplied)) {
      throw new ApiException(HttpStatus.PRECONDITION_FAILED,
          "RESOURCE_VERSION_MISMATCH", "도시 상태가 변경되었습니다.");
    }
    return current.value();
  }

  /**
   * 초안이나 안전정보가 바뀌었을 때 삭제·상태 변경 전에 다시 확인하도록 해당 버전을 도시 ETag에 반영함.
   * 단순한 편집권 갱신으로 도시 버전이 바뀌지 않도록 편집권 만료 시각은 계산에서 제외함.
   *
   * @param id 조회할 도시 ID
   * @return 현재 도시 관리 정보와 큰따옴표를 포함하는 강한 ETag
   * @see "docs/backend/api-v1.md §10 동시성·재시도·일관성"
   */
  private Versioned<City> findById(long id) {
    City city = cities.find(id);
    try {
      String validator = city.toString();
      String etag = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
          .digest(validator.getBytes(StandardCharsets.UTF_8)));
      return new Versioned<>(city, "\"" + etag + "\"");
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  /**
   * 관리자 도시 목록을 한 페이지 단위로 전달함.
   *
   * @param items 현재 페이지의 도시 요약, 일치하는 도시가 없으면 빈 목록
   * @param nextCursor 같은 조회 조건에서 사용할 다음 커서, 마지막 페이지이면 {@code null}
   */
  public record Page(List<City> items, String nextCursor) {}
  /**
   * 다음 도시 목록 조회의 위치와 검색 조건을 함께 보관함.
   *
   * @param before 직전 페이지 마지막 항목의 ID로 다음 조회에서는 이 값을 제외함
   * @param query 앞뒤 공백을 제거한 검색어, 조건이 없으면 빈 문자열
   * @param visibility 공개 상태 필터, 미지정 시 빈 문자열
   */
  public record Cursor(long before, String query, String visibility) {}
  /**
   * 생성 직후 도시와 별도로 편집할 초안을 식별함.
   *
   * @param city 새로 등록한 도시의 관리 정보
   * @param draftRevisionId 최초 초안 ID
   */
  public record Created(City city, String draftRevisionId) {}
}
