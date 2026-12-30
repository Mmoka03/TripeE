package com.tripee.backend.controller.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.CityId;
import com.tripee.backend.repository.admin.jdbc.PhotoRightsRepository.Asset;
import com.tripee.backend.repository.admin.jdbc.PhotoRightsRepository.Evidence;
import com.tripee.backend.service.admin.PhotoService;
import com.tripee.backend.service.admin.PhotoService.Items;
import jakarta.servlet.http.HttpSession;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;

/** 도시 사진의 등록, 권리 검수, 공개 차단 및 비공개 증빙 관리를 담당함. */
@RestController
@Profile("postgres")
@RequestMapping("/api/v1/admin/cities/{cityId}/photo-assets")
public class PhotoController {
  private final PhotoService photos;

  /**
   * 도시별 사진 처리와 권리 검수 요청에 사용할 서비스를 연결함.
   *
   * @param photos 도시 사진, 권리 검수 내역과 비공개 증빙을 관리하는 서비스
   */
  public PhotoController(PhotoService photos) {
    this.photos = photos;
  }

  /**
   * 도시 초안에 재사용할 사진을 고르기 위해 편집권으로 해당 도시에 등록된 사진을 조회함.
   * 선택한 사진은 초안 저장 시 {@code photoAssetId}로 연결함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param token 현재 편집 창에 발급된 {@code X-Edit-Lock-Token} 헤더 값
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param session 현재 편집권을 발급받은 로그인 세션
   * @return 초안에 연결할 수 있는 도시 소유 사진과 각 사진의 권리·차단 상태
   * @see "docs/backend/openapi-v1.json · listPhotoAssets"
   */
  @GetMapping
  public Items<Asset> list(@PathVariable String cityId, @RequestHeader("X-Edit-Lock-Token") String token,
                           Authentication authentication, HttpSession session) {
    return photos.list(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, session);
  }

  /**
   * 다른 관리자가 도시를 편집하는 중에도 권리 문제에 대응할 수 있도록 편집권 없이 사진별 공개·검수 상태를 확인함.
   * 정정·재검수·차단 해제에는 이 목록의 {@code rightsVersion}을 큰따옴표로 감싸 {@code If-Match}에 전달함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @return 사진별 권리 버전, 검수 상태, 공개 여부와 원본 보유 여부를 포함한 목록
   * @see "docs/backend/openapi-v1.json · listPhotoRights"
   */
  @GetMapping("/rights")
  public Items<Asset> rights(@PathVariable String cityId) {
    return photos.rights(CityId.parse(cityId));
  }

  /**
   * 도시에서 사용할 사진을 권리 정보 및 선택적 증빙과 함께 등록하고 패널용 이미지 경로를 반환함.
   * 등록만으로는 공개되지 않으며, 반환된 사진 ID를 초안의 {@code photos}에 넣어 저장한 뒤 게시해야 함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param token 현재 편집 창에 발급된 {@code X-Edit-Lock-Token} 헤더 값
   * @param file 등록할 JPEG·PNG·WebP 파일. 최대 10 MiB, 4천만 픽셀
   * @param metadata 출처 유형, 이용 조건과 명시적 권리 확인을 담은 JSON 부분
   * @param evidence 선택 사항인 JPEG 또는 PNG 증빙 파일. 첨부하지 않으면 {@code null}
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param session 업로드 전후로 편집권을 확인할 로그인 세션
   * @return 201 응답. 등록한 사진 정보와 패널용 이미지의 {@code Location} 헤더
   * @see "docs/backend/openapi-v1.json · uploadPhoto"
   */
  @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResponseEntity<Asset> upload(@PathVariable String cityId, @RequestHeader("X-Edit-Lock-Token") String token,
      @RequestPart("file") MultipartFile file, @RequestPart("metadata") JsonNode metadata,
      @RequestPart(value = "evidence", required = false) MultipartFile evidence,
      Authentication authentication, HttpSession session) {
    Asset asset = photos.upload(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, session, file, metadata, evidence);
    return ResponseEntity.created(URI.create(asset.imageUrl())).body(asset);
  }

  /**
   * 도시 본문과 안전정보는 계속 제공하면서 권리 문제가 의심되는 사진만 즉시 차단함.
   * 긴급 조치이므로 {@code If-Match} 없이 차단하며, 다시 공개하려면 재검수와 별도의 차단 해제가 필요함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param photoId 해당 도시에 등록된 사진 ID
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param session 권리 변경 직전에 만료 여부를 확인할 관리자 세션
   * @return 차단 시각이 기록되고 기존 권리 확인 시각이 비워진 사진 정보
   * @see "docs/backend/openapi-v1.json · blockPhoto"
   */
  @PostMapping("/{photoId}/block")
  public Asset block(@PathVariable String cityId, @PathVariable String photoId,
                     Authentication authentication, HttpSession session) {
    return photos.block(CityId.parse(cityId), id(photoId), Long.parseLong(authentication.getName()), session);
  }

  /**
   * 잘못 표기한 저작자 이름만 정정하고 사진의 이용 조건과 검수 상태는 유지함.
   * 라이선스 변경이 필요하면 먼저 사진을 차단하고 권리 재검수를 진행해야 함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param photoId 해당 도시에 등록된 사진 ID
   * @param version 사진의 최신 {@code rightsVersion}을 큰따옴표로 감싼 {@code If-Match}
   * @param body 정정할 {@code creatorName}만 포함하는 JSON 객체
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param session 권리 변경 직전에 만료 여부를 확인할 관리자 세션
   * @return 저작자명과 권리 버전을 갱신한 사진 정보
   * @see "docs/backend/openapi-v1.json · correctPhoto"
   */
  @PostMapping("/{photoId}/correct")
  public Asset correct(@PathVariable String cityId, @PathVariable String photoId,
      @RequestHeader(value = "If-Match", required = false) String version, @RequestBody JsonNode body,
      Authentication authentication, HttpSession session) {
    return photos.correct(CityId.parse(cityId), id(photoId), Long.parseLong(authentication.getName()), session, version, body);
  }

  /**
   * 출처나 이용 조건을 다시 확인한 결과와 증빙을 해당 사진의 권리 이력에 추가함.
   * 차단된 사진은 재검수에 성공해도 차단 상태가 유지되므로 공개하려면 새 권리 버전으로 해제를 요청해야 함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param photoId 해당 도시에 등록된 사진 ID
   * @param version 사진의 최신 {@code rightsVersion}을 큰따옴표로 감싼 {@code If-Match}
   * @param metadata 재확인한 출처·라이선스·이용 조건과 권리 확인을 담은 JSON 부분
   * @param evidence 선택 사항인 JPEG 또는 PNG 증빙 파일. 첨부하지 않으면 {@code null}
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param session 권리 변경 직전에 만료 여부를 확인할 관리자 세션
   * @return 새 검수 정보와 권리 버전이 반영된 사진. 기존 차단 상태는 유지
   * @see "docs/backend/openapi-v1.json · reviewPhoto"
   */
  @PostMapping(value = "/{photoId}/review", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public Asset review(@PathVariable String cityId, @PathVariable String photoId,
      @RequestHeader(value = "If-Match", required = false) String version, @RequestPart("metadata") JsonNode metadata,
      @RequestPart(value = "evidence", required = false) MultipartFile evidence,
      Authentication authentication, HttpSession session) {
    return photos.review(CityId.parse(cityId), id(photoId), Long.parseLong(authentication.getName()), session, version, metadata, evidence);
  }

  /**
   * 재검수를 마친 사진을 다시 노출할 수 있도록 최신 권리 버전을 확인하고 차단을 해제함.
   * 현재 공개된 도시의 게시본에 연결된 사진만 사용자에게 다시 표시됨.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param photoId 해당 도시에 등록된 사진 ID
   * @param version 사진의 최신 {@code rightsVersion}을 큰따옴표로 감싼 {@code If-Match}
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param session 권리 변경 직전에 만료 여부를 확인할 관리자 세션
   * @return 차단 해제 후 최신 권리 버전과 현재 공개 여부가 반영된 사진
   * @see "docs/backend/openapi-v1.json · releasePhoto"
   */
  @PostMapping("/{photoId}/release")
  public Asset release(@PathVariable String cityId, @PathVariable String photoId,
      @RequestHeader(value = "If-Match", required = false) String version,
      Authentication authentication, HttpSession session) {
    return photos.release(CityId.parse(cityId), id(photoId), Long.parseLong(authentication.getName()), session, version);
  }

  /**
   * 권리 분쟁이나 사후 검토 시 누가 어떤 조건으로 사진 사용을 확인했는지 조회함.
   * 도시를 삭제한 뒤에도 보존 중인 증빙은 기존 도시 ID와 사진 ID로 조회할 수 있음.
   *
   * @param cityId 도시 삭제 후에도 증빙에 남아 있는 도시 참조 ID
   * @param photoId 증빙이 참조하는 원래 사진 ID
   * @return 검수별 권리 정보, 검수자, 파일 첨부 여부와 폐기 보류 상태
   * @see "docs/backend/openapi-v1.json · listPhotoEvidence"
   */
  @GetMapping("/{photoId}/evidence")
  public Items<Evidence> evidence(@PathVariable String cityId, @PathVariable String photoId) {
    return photos.evidence(CityId.parse(cityId), id(photoId));
  }

  /**
   * 분쟁 대응 등에 필요한 증빙을 자동 폐기에서 제외하거나 보류를 해제할 때 사용함.
   * 도시 삭제 후에도 해당 사진에 남아 있는 모든 증빙에 일괄 적용함.
   *
   * @param cityId 도시 삭제 후에도 증빙에 남아 있는 도시 참조 ID
   * @param photoId 증빙이 참조하는 원래 사진 ID
   * @param body {@code retentionHold}가 참이면 폐기를 보류하고 거짓이면 보류를 해제
   * @param session 증빙 잠금을 얻은 시점에 유효성을 확인할 관리자 세션
   * @return 보류 설정을 반영한 해당 사진의 증빙 목록
   * @see "docs/backend/openapi-v1.json · setPhotoEvidenceHold"
   */
  @PutMapping("/{photoId}/evidence/hold")
  public Items<Evidence> hold(@PathVariable String cityId, @PathVariable String photoId,
                              @RequestBody JsonNode body, HttpSession session) {
    return photos.hold(CityId.parse(cityId), id(photoId), session, body);
  }

  /**
   * 관리자가 촬영 원본과 가공 사진을 대조할 수 있도록 보관 중인 비공개 원본을 첨부 파일로 제공함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param photoId 해당 도시에 등록된 사진 ID
   * @return 캐시 저장을 금지한 비공개 원본의 첨부 파일 응답
   * @see "docs/backend/openapi-v1.json · downloadPhotoOriginal"
   */
  @GetMapping("/{photoId}/original")
  public ResponseEntity<byte[]> original(@PathVariable String cityId, @PathVariable String photoId) {
    return download(photos.original(CityId.parse(cityId), id(photoId)));
  }

  /**
   * 관리자가 특정 검수 기록의 근거 자료를 확인할 때 첨부된 증빙 파일을 내려줌.
   * 도시 삭제 후에도 보존 중인 파일은 기존 도시·사진·증빙 ID로 요청할 수 있음.
   *
   * @param cityId 도시 삭제 후에도 증빙에 남아 있는 도시 참조 ID
   * @param photoId 증빙이 참조하는 원래 사진 ID
   * @param evidenceId 증빙 목록에서 파일 첨부가 확인된 기록의 ID
   * @return 선택한 검수 시점의 증빙 파일을 담은 첨부 응답
   * @see "docs/backend/openapi-v1.json · downloadPhotoEvidence"
   */
  @GetMapping("/{photoId}/evidence/{evidenceId}/file")
  public ResponseEntity<byte[]> evidenceFile(@PathVariable String cityId, @PathVariable String photoId,
                                              @PathVariable String evidenceId) {
    return download(photos.evidenceFile(CityId.parse(cityId), id(photoId), id(evidenceId)));
  }

  /**
   * 브라우저가 파일 유형을 추측하거나 내용을 캐시하지 않도록 다운로드 헤더를 지정함.
   *
   * @param bytes 조회 권한과 경로를 확인한 원본 또는 증빙 파일의 내용
   * @return 본문을 이진 첨부 파일로 지정하고 저장과 유형 추측을 금지한 응답
   */
  private static ResponseEntity<byte[]> download(byte[] bytes) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_OCTET_STREAM)
        .header("Content-Disposition", "attachment").header("X-Content-Type-Options", "nosniff").body(bytes);
  }

  /**
   * 선행 0이 없고 양의 {@code long} 범위에 드는 사진·증빙 ID만 허용함.
   *
   * @param raw 경로에서 받은 사진 또는 증빙 ID 문자열
   * @return 저장소 조회에 사용할 양의 정수 ID
   * @throws ApiException 선행 0이 있거나 양의 정수 형식 또는 범위를 벗어난 경우
   */
  private static long id(String raw) {
    try {
      if (!raw.matches("[1-9][0-9]{0,18}")) throw new NumberFormatException();
      return Long.parseLong(raw);
    } catch (NumberFormatException invalid) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "식별자를 확인해 주세요.");
    }
  }
}
