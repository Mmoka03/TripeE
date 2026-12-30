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

  public PhotoController(PhotoService photos) {
    this.photos = photos;
  }

  /** 편집권을 확인한 뒤 도시 편집에 사용할 사진 목록을 반환함. */
  @GetMapping
  public Items<Asset> list(@PathVariable String cityId, @RequestHeader("X-Edit-Lock-Token") String token,
                           Authentication authentication, HttpSession session) {
    return photos.list(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, session);
  }

  /** 도시 편집권과 별도로 권리 검수용 사진 목록을 조회함. */
  @GetMapping("/rights")
  public Items<Asset> rights(@PathVariable String cityId) {
    return photos.rights(CityId.parse(cityId));
  }

  /** 사진, 권리 정보와 선택적 증빙을 받아 등록하고 이미지 경로를 반환함. */
  @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResponseEntity<Asset> upload(@PathVariable String cityId, @RequestHeader("X-Edit-Lock-Token") String token,
      @RequestPart("file") MultipartFile file, @RequestPart("metadata") JsonNode metadata,
      @RequestPart(value = "evidence", required = false) MultipartFile evidence,
      Authentication authentication, HttpSession session) {
    Asset asset = photos.upload(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, session, file, metadata, evidence);
    return ResponseEntity.created(URI.create(asset.imageUrl())).body(asset);
  }

  /** 긴급 조치를 위해 버전 헤더 없이 사진 공개 차단을 요청함. */
  @PostMapping("/{photoId}/block")
  public Asset block(@PathVariable String cityId, @PathVariable String photoId,
                     Authentication authentication, HttpSession session) {
    return photos.block(CityId.parse(cityId), id(photoId), Long.parseLong(authentication.getName()), session);
  }

  /** 확인한 사진 버전을 기준으로 저작자 표기를 정정함. */
  @PostMapping("/{photoId}/correct")
  public Asset correct(@PathVariable String cityId, @PathVariable String photoId,
      @RequestHeader(value = "If-Match", required = false) String version, @RequestBody JsonNode body,
      Authentication authentication, HttpSession session) {
    return photos.correct(CityId.parse(cityId), id(photoId), Long.parseLong(authentication.getName()), session, version, body);
  }

  /** 검수한 권리 정보와 선택적 증빙을 지정한 사진 버전에 반영함. */
  @PostMapping(value = "/{photoId}/review", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public Asset review(@PathVariable String cityId, @PathVariable String photoId,
      @RequestHeader(value = "If-Match", required = false) String version, @RequestPart("metadata") JsonNode metadata,
      @RequestPart(value = "evidence", required = false) MultipartFile evidence,
      Authentication authentication, HttpSession session) {
    return photos.review(CityId.parse(cityId), id(photoId), Long.parseLong(authentication.getName()), session, version, metadata, evidence);
  }

  /** 검수한 사진 버전을 확인하고 공개 차단 해제를 요청함. */
  @PostMapping("/{photoId}/release")
  public Asset release(@PathVariable String cityId, @PathVariable String photoId,
      @RequestHeader(value = "If-Match", required = false) String version,
      Authentication authentication, HttpSession session) {
    return photos.release(CityId.parse(cityId), id(photoId), Long.parseLong(authentication.getName()), session, version);
  }

  /** 사진에 연결된 권리 증빙 목록을 반환함. */
  @GetMapping("/{photoId}/evidence")
  public Items<Evidence> evidence(@PathVariable String cityId, @PathVariable String photoId) {
    return photos.evidence(CityId.parse(cityId), id(photoId));
  }

  /** 해당 사진의 증빙에 일괄 적용할 보존 설정을 전달함. */
  @PutMapping("/{photoId}/evidence/hold")
  public Items<Evidence> hold(@PathVariable String cityId, @PathVariable String photoId,
                              @RequestBody JsonNode body, HttpSession session) {
    return photos.hold(CityId.parse(cityId), id(photoId), session, body);
  }

  /** 비공개 원본 사진을 첨부 파일로 내려줌. */
  @GetMapping("/{photoId}/original")
  public ResponseEntity<byte[]> original(@PathVariable String cityId, @PathVariable String photoId) {
    return download(photos.original(CityId.parse(cityId), id(photoId)));
  }

  /** 도시, 사진과 증빙 ID로 지정한 증빙 파일을 내려줌. */
  @GetMapping("/{photoId}/evidence/{evidenceId}/file")
  public ResponseEntity<byte[]> evidenceFile(@PathVariable String cityId, @PathVariable String photoId,
                                              @PathVariable String evidenceId) {
    return download(photos.evidenceFile(CityId.parse(cityId), id(photoId), id(evidenceId)));
  }

  /** 브라우저가 파일 유형을 추측하거나 내용을 캐시하지 않도록 다운로드 헤더를 지정함. */
  private static ResponseEntity<byte[]> download(byte[] bytes) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_OCTET_STREAM)
        .header("Content-Disposition", "attachment").header("X-Content-Type-Options", "nosniff").body(bytes);
  }

  /** 선행 0이 없고 양의 {@code long} 범위에 드는 사진·증빙 ID만 허용함. */
  private static long id(String raw) {
    try {
      if (!raw.matches("[1-9][0-9]{0,18}")) throw new NumberFormatException();
      return Long.parseLong(raw);
    } catch (NumberFormatException invalid) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "식별자를 확인해 주세요.");
    }
  }
}
