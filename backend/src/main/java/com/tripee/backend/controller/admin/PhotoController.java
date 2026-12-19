package com.tripee.backend.controller.admin;

import com.tripee.backend.model.admin.CityId;
import com.tripee.backend.repository.admin.PhotoRepository.PhotoAsset;
import com.tripee.backend.service.admin.PhotoService;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;

@RestController
@Profile("postgres")
public class PhotoController {
  private final PhotoService photos;

  public PhotoController(PhotoService photos) {
    this.photos = photos;
  }

  @GetMapping("/api/v1/admin/cities/{cityId}/photo-assets")
  public PhotoService.Items list(@PathVariable String cityId, @RequestHeader("X-Edit-Lock-Token") String token,
                                 Authentication authentication, HttpServletRequest request) {
    return photos.list(CityId.parse(cityId), Long.parseLong(authentication.getName()),
        token, request.getSession(false));
  }

  @PostMapping(value = "/api/v1/admin/cities/{cityId}/photo-assets", consumes = "multipart/form-data")
  public ResponseEntity<PhotoAsset> upload(
      @PathVariable String cityId, @RequestHeader("X-Edit-Lock-Token") String token,
      @RequestPart("file") MultipartFile file, @RequestPart("metadata") JsonNode metadata,
      Authentication authentication, HttpServletRequest request) {
    long id = CityId.parse(cityId);
    var asset = photos.upload(id, Long.parseLong(authentication.getName()), token, request.getSession(false), file, metadata);
    return ResponseEntity.created(URI.create("/api/v1/media/photo-assets/" + asset.id())).body(asset);
  }
}
