package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.repository.admin.PhotoRepository;
import com.tripee.backend.repository.admin.PhotoRepository.PhotoAsset;
import jakarta.servlet.http.HttpSession;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import javax.imageio.IIOException;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;

@Service
@Profile("postgres")
public class PhotoService {
  private static final long MAX_IMAGE_BYTES = 10L * 1024 * 1024;
  private final PhotoRepository photos;
  private final EditLockService locks;
  private final Path storage;

  public PhotoService(PhotoRepository photos, EditLockService locks,
                      @Value("${tripee.photos.directory:./data/photos}") String storage) {
    this.photos = photos;
    this.locks = locks;
    this.storage = Path.of(storage).toAbsolutePath().normalize();
  }

  public PhotoAsset upload(long cityId, long actorId, String token, HttpSession session,
                           MultipartFile file, JsonNode metadata) {
    validateMetadata(metadata);
    locks.withLease(cityId, actorId, token, session, () -> null);
    Path path;
    try {
      path = storeImage(normalizeImage(file));
    } catch (IOException failure) {
      throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "사진을 저장할 수 없습니다.");
    }

    // 이미지 처리 중 편집권이 만료될 수 있으므로 등록 직전에 다시 확인한다.
    try {
      return locks.withLease(cityId, actorId, token, session, () -> photos.insert(cityId, path.getFileName().toString(),
          metadata.get("sourceUrl").asString(), nullable(metadata.get("creatorName")),
          nullable(metadata.get("licenseName")), nullable(metadata.get("licenseUrl")),
          nullable(metadata.get("usageNote")), metadata.get("rightsConfirmed").asBoolean()));
    } catch (RuntimeException failed) {
      deleteAfterRegistrationFailure(path, failed);
      throw failed;
    }
  }

  private static byte[] normalizeImage(MultipartFile file) throws IOException {
    if (file.isEmpty() || file.getSize() > MAX_IMAGE_BYTES) {
      throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE", "사진 크기를 확인해 주세요.");
    }
    byte[] data = file.getBytes();
    try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
      var readers = ImageIO.getImageReaders(input);
      if (!readers.hasNext()) throw unsupported();
      ImageReader reader = readers.next();
      try {
        reader.setInput(input, true, true);
        validateImageHeader(reader, file.getContentType());
        return encodePng(reader.read(0));
      } finally {
        reader.dispose();
      }
    } catch (IIOException invalidImage) {
      throw unsupported();
    }
  }

  private static void validateImageHeader(ImageReader reader, String declared) throws IOException {
    String format = reader.getFormatName().toLowerCase(Locale.ROOT);
    if (!Set.of("jpeg", "jpg", "png", "webp").contains(format)) throw unsupported();
    String expected = format.equals("jpg") || format.equals("jpeg") ? "image/jpeg" : "image/" + format;
    if (!expected.equalsIgnoreCase(declared)) throw unsupported();
    int width = reader.getWidth(0);
    int height = reader.getHeight(0);
    if (width <= 0 || height <= 0 || (long) width * height > 40_000_000L) {
      throw ApiException.validation("/file", "사진 해상도를 확인해 주세요.");
    }
  }

  private static byte[] encodePng(BufferedImage image) throws IOException {
    if (image == null) throw unsupported();
    var output = new ByteArrayOutputStream();
    if (!ImageIO.write(image, "png", output)) throw unsupported();
    byte[] normalized = output.toByteArray();
    if (normalized.length > MAX_IMAGE_BYTES) {
      throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE", "저장할 사진 크기가 너무 큽니다.");
    }
    return normalized;
  }

  private Path storeImage(byte[] normalized) throws IOException {
    Files.createDirectories(storage);
    Path path = storage.resolve(UUID.randomUUID() + ".png");
    return Files.write(path, normalized, StandardOpenOption.CREATE_NEW);
  }

  private static void deleteAfterRegistrationFailure(Path path, RuntimeException failed) {
    try {
      Files.deleteIfExists(path);
    } catch (IOException cleanupFailure) {
      failed.addSuppressed(cleanupFailure);
    }
  }

  private static void validateMetadata(JsonNode data) {
    var keys = Set.of("sourceUrl", "creatorName", "licenseName", "licenseUrl", "usageNote", "rightsConfirmed");
    if (data == null || !data.isObject()) throw invalid("/metadata");
    for (String key : keys.stream().sorted().toList()) {
      if (!data.has(key)) throw invalid("/metadata/" + key);
    }
    if (data.size() != keys.size()) throw invalid("/metadata");
    if (!data.get("sourceUrl").isString()) throw invalid("/metadata/sourceUrl");
    if (!data.get("rightsConfirmed").isBoolean()) throw invalid("/metadata/rightsConfirmed");
    validateUrl(data.get("sourceUrl").asString(), "/metadata/sourceUrl");
    for (var key : List.of("creatorName", "licenseName", "licenseUrl", "usageNote")) {
      JsonNode value = data.get(key);
      int max = key.equals("licenseUrl") ? 4096 : key.equals("usageNote") ? 2000 : 200;
      if (!value.isNull() && (!value.isString() || value.asString().isBlank()
          || value.asString().codePointCount(0, value.asString().length()) > max)) throw invalid("/metadata/" + key);
    }
    if (!data.get("licenseUrl").isNull()) validateUrl(data.get("licenseUrl").asString(), "/metadata/licenseUrl");
    if (data.get("rightsConfirmed").asBoolean() && data.get("licenseName").isNull()
        && data.get("usageNote").isNull()) throw invalid("/metadata/usageNote");
  }

  private static void validateUrl(String url, String path) {
    if (!HttpUrl.isValid(url)) throw invalid(path);
  }

  private static String nullable(JsonNode value) {
    return value.isNull() ? null : value.asString();
  }

  private static ApiException invalid(String path) {
    return ApiException.validation(path, "사진 정보를 확인해 주세요.");
  }

  private static ApiException unsupported() {
    return new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", "지원하지 않는 사진 형식입니다.");
  }

  public Items list(long cityId, long actorId, String token, HttpSession session) {
    return locks.withLease(cityId, actorId, token, session, () -> new Items(photos.list(cityId)));
  }

  public record Items(List<PhotoAsset> items) {}
}
