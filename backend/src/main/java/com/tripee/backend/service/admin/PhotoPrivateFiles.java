package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;

final class PhotoPrivateFiles {
  private static final int LIMIT = 10 * 1024 * 1024;
  private final Path root;

  PhotoPrivateFiles(Path root) {
    this.root = root;
  }

  String saveEvidence(MultipartFile file) {
    if (file == null) return null;
    if (file.isEmpty() || file.getSize() > LIMIT) {
      throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE", "증빙 파일 크기를 확인해 주세요.");
    }
    try {
      byte[] data = file.getBytes();
      String suffix = validate(data, file.getContentType());
      Path folder = Files.createDirectories(root.resolve("evidence"));
      if (!folder.toRealPath().equals(root.toRealPath().resolve("evidence"))) throw new IOException();
      String key = "evidence/" + UUID.randomUUID() + suffix;
      Path path = Files.createFile(root.resolve(key));
      try {
        Files.write(path, data);
        return key;
      } catch (IOException | RuntimeException failure) {
        discard(key, failure);
        throw failure;
      }
    } catch (IOException | SecurityException failure) {
      throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "증빙 파일을 저장할 수 없어요.");
    }
  }

  private static String validate(byte[] bytes, String type) {
    try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
      Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
      if (!readers.hasNext()) throw unsupported();
      ImageReader reader = readers.next();
      try {
        String format = reader.getFormatName();
        boolean jpeg = "JPEG".equalsIgnoreCase(format) && "image/jpeg".equalsIgnoreCase(type);
        boolean png = "PNG".equalsIgnoreCase(format) && "image/png".equalsIgnoreCase(type);
        if (!jpeg && !png) throw unsupported();
        reader.setInput(input, true, true);
        if ((long) reader.getWidth(0) * reader.getHeight(0) > 40_000_000) throw PhotoRights.invalid();
        if (reader.read(0) == null) throw unsupported();
        return jpeg ? ".jpg" : ".png";
      } finally {
        reader.dispose();
      }
    } catch (IOException | IllegalArgumentException invalid) {
      throw unsupported();
    }
  }

  private static ApiException unsupported() {
    return new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", "증빙은 JPEG 또는 PNG만 지원해요.");
  }

  void discard(String key, Throwable failure) {
    if (key == null) return;
    try {
      Files.deleteIfExists(root.resolve(key));
    } catch (IOException | SecurityException cleanup) {
      failure.addSuppressed(cleanup);
    }
  }

  byte[] read(String folder, String key) {
    try {
      Path path = root.resolve(key).normalize();
      if (!root.resolve(folder).equals(path.getParent())
          || !path.toRealPath().equals(root.toRealPath().resolve(root.relativize(path)))
          || !Files.isRegularFile(path) || Files.size(path) > LIMIT) throw PhotoService.notFound();
      try (InputStream stream = Files.newInputStream(path)) {
        byte[] bytes = stream.readNBytes(LIMIT + 1);
        if (bytes.length == 0 || bytes.length > LIMIT) throw PhotoService.notFound();
        return bytes;
      }
    } catch (IOException | SecurityException failure) {
      throw PhotoService.notFound();
    }
  }
}
