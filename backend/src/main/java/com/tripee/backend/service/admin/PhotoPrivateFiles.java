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

/** 비공개 권리 증빙을 저장하고 원본 또는 증빙 폴더에서만 다운로드할 파일을 읽음. */
final class PhotoPrivateFiles {
  /** 증빙 업로드와 비공개 원본·증빙 읽기에 공통으로 적용하는 파일당 바이트 한도임. */
  private static final int LIMIT = 10 * 1024 * 1024;
  private final Path root;

  /**
   * 비공개 원본과 증빙의 저장 경로 기준을 정함.
   *
   * @param root 정규화된 사진 저장소의 절대 경로
   */
  PhotoPrivateFiles(Path root) {
    this.root = root;
  }

  /**
   * 첨부한 증빙의 크기와 형식을 검사한 뒤 임의의 키로 저장하고 쓰기 실패 시 잔여 파일을 정리함.
   *
   * @param file JPEG 또는 PNG 증빙 이미지, 첨부하지 않으면 {@code null}
   * @return 새 증빙의 저장 키, 첨부가 없으면 {@code null}
   * @throws ApiException 크기나 형식이 허용 범위를 벗어나거나 파일을 저장할 수 없는 경우
   */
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

  /**
   * 실제 형식과 요청에 명시한 형식이 일치하고 픽셀 수 제한을 만족하는 JPEG와 PNG만 허용함.
   *
   * @param bytes 첨부한 증빙의 전체 바이트
   * @param type 요청에서 선언한 미디어 형식
   * @return 실제 이미지 형식에 맞는 확장자
   * @throws ApiException 지원하지 않는 이미지이거나 4천만 픽셀을 초과한 경우
   */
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

  /**
   * 증빙으로 사용할 수 있는 파일 형식을 안내함.
   *
   * @return 415 증빙 형식 오류
   */
  private static ApiException unsupported() {
    return new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", "증빙은 JPEG 또는 PNG만 지원해요.");
  }

  /**
   * 증빙 저장을 취소하고 삭제 도중 발생한 오류를 원래 예외에 덧붙임.
   *
   * @param key 이번 요청에서 생성한 증빙 키, 없으면 {@code null}
   * @param failure 정리 오류를 부가 예외로 기록할 최초 실패
   */
  void discard(String key, Throwable failure) {
    if (key == null) return;
    try {
      Files.deleteIfExists(root.resolve(key));
    } catch (IOException | SecurityException cleanup) {
      failure.addSuppressed(cleanup);
    }
  }

  /**
   * 지정된 폴더의 실제 파일만 열고 읽는 도중에도 최대 크기를 초과하지 않았는지 확인함.
   *
   * @param folder 허용할 비공개 하위 폴더 이름
   * @param key DB에서 확인한 파일의 상대 경로
   * @return 크기 제한을 통과한 원본 또는 증빙의 바이트
   * @throws ApiException 허용 폴더의 정상 파일로 확인할 수 없거나 읽기 실패 시
   */
  byte[] read(String folder, String key) {
    try {
      Path path = root.resolve(key).normalize();
      if (!root.resolve(folder).equals(path.getParent())
          || !path.toRealPath().equals(root.toRealPath().resolve(root.relativize(path)))
          || !Files.isRegularFile(path) || Files.size(path) > LIMIT) throw PhotoService.notFound();
      try (InputStream stream = Files.newInputStream(path)) {
        // 크기 검사 뒤 파일이 바뀌는 경우에도 한도 초과를 감지하도록 한 바이트만 더 읽음.
        byte[] bytes = stream.readNBytes(LIMIT + 1);
        if (bytes.length == 0 || bytes.length > LIMIT) throw PhotoService.notFound();
        return bytes;
      }
    } catch (IOException | SecurityException failure) {
      throw PhotoService.notFound();
    }
  }
}
