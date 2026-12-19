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

@RestController
@Profile("postgres")
@RequestMapping("/api/v1/admin/cities/{cityId}/photo-assets")
public class PhotoController {
  private final PhotoService photos;

  public PhotoController(PhotoService photos) {
    this.photos = photos;
  }

  @GetMapping
  public Items<Asset> list(@PathVariable String cityId, @RequestHeader("X-Edit-Lock-Token") String token,
                           Authentication authentication, HttpSession session) {
    return photos.list(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, session);
  }

  @GetMapping("/rights")
  public Items<Asset> rights(@PathVariable String cityId) {
    return photos.rights(CityId.parse(cityId));
  }

  @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResponseEntity<Asset> upload(@PathVariable String cityId, @RequestHeader("X-Edit-Lock-Token") String token,
      @RequestPart("file") MultipartFile file, @RequestPart("metadata") JsonNode metadata,
      @RequestPart(value = "evidence", required = false) MultipartFile evidence,
      Authentication authentication, HttpSession session) {
    Asset asset = photos.upload(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, session, file, metadata, evidence);
    return ResponseEntity.created(URI.create(asset.imageUrl())).body(asset);
  }

  @PostMapping("/{photoId}/block")
  public Asset block(@PathVariable String cityId, @PathVariable String photoId,
                     Authentication authentication, HttpSession session) {
    return photos.block(CityId.parse(cityId), id(photoId), Long.parseLong(authentication.getName()), session);
  }

  @PostMapping("/{photoId}/correct")
  public Asset correct(@PathVariable String cityId, @PathVariable String photoId,
      @RequestHeader(value = "If-Match", required = false) String version, @RequestBody JsonNode body,
      Authentication authentication, HttpSession session) {
    return photos.correct(CityId.parse(cityId), id(photoId), Long.parseLong(authentication.getName()), session, version, body);
  }

  @PostMapping(value = "/{photoId}/review", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public Asset review(@PathVariable String cityId, @PathVariable String photoId,
      @RequestHeader(value = "If-Match", required = false) String version, @RequestPart("metadata") JsonNode metadata,
      @RequestPart(value = "evidence", required = false) MultipartFile evidence,
      Authentication authentication, HttpSession session) {
    return photos.review(CityId.parse(cityId), id(photoId), Long.parseLong(authentication.getName()), session, version, metadata, evidence);
  }

  @PostMapping("/{photoId}/release")
  public Asset release(@PathVariable String cityId, @PathVariable String photoId,
      @RequestHeader(value = "If-Match", required = false) String version,
      Authentication authentication, HttpSession session) {
    return photos.release(CityId.parse(cityId), id(photoId), Long.parseLong(authentication.getName()), session, version);
  }

  @GetMapping("/{photoId}/evidence")
  public Items<Evidence> evidence(@PathVariable String cityId, @PathVariable String photoId) {
    return photos.evidence(CityId.parse(cityId), id(photoId));
  }

  @PutMapping("/{photoId}/evidence/hold")
  public Items<Evidence> hold(@PathVariable String cityId, @PathVariable String photoId,
                              @RequestBody JsonNode body, HttpSession session) {
    return photos.hold(CityId.parse(cityId), id(photoId), session, body);
  }

  @GetMapping("/{photoId}/original")
  public ResponseEntity<byte[]> original(@PathVariable String cityId, @PathVariable String photoId) {
    return download(photos.original(CityId.parse(cityId), id(photoId)));
  }

  @GetMapping("/{photoId}/evidence/{evidenceId}/file")
  public ResponseEntity<byte[]> evidenceFile(@PathVariable String cityId, @PathVariable String photoId,
                                              @PathVariable String evidenceId) {
    return download(photos.evidenceFile(CityId.parse(cityId), id(photoId), id(evidenceId)));
  }

  private static ResponseEntity<byte[]> download(byte[] bytes) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_OCTET_STREAM)
        .header("Content-Disposition", "attachment").header("X-Content-Type-Options", "nosniff").body(bytes);
  }

  private static long id(String raw) {
    try {
      if (!raw.matches("[1-9][0-9]{0,18}")) throw new NumberFormatException();
      return Long.parseLong(raw);
    } catch (NumberFormatException invalid) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "식별자를 확인해 주세요.");
    }
  }
}
