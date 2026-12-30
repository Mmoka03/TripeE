package com.tripee.backend.service.admin;

import com.tripee.backend.repository.admin.PhotoRepository;
import com.tripee.backend.common.exception.ApiException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;

/** 요청자의 조회 범위에서 제공 가능한 가공 사진을 찾아 파일 유형과 함께 반환함. */
@Service
@Profile("postgres")
public class PhotoFileService {
  private final PhotoRepository photos;
  private final Path storage;

  /**
   * 사진 접근 권한과 파일 경로를 검사할 저장소를 연결함.
   *
   * @param photos 요청자의 조회 범위와 사진 크기로 저장 키를 찾는 저장소
   * @param directory 사진 저장소의 기준 디렉터리 경로
   */
  public PhotoFileService(PhotoRepository photos, @Value("${tripee.photos.directory:./data/photos}") String directory) {
    this.photos = photos;
    this.storage = Path.of(directory).toAbsolutePath().normalize();
  }

  /**
   * 기본 크기의 사진을 읽음.
   *
   * @param id 사진 자산 ID
   * @param administrator 유효한 관리자 세션으로 확인되어 비공개 사진 조회가 가능한지 여부
   * @return 패널에 표시할 이미지 바이트와 미디어 형식
   * @throws ApiException 사진에 접근할 수 없거나 파일이 유효하지 않은 경우
   */
  public Image read(long id, boolean administrator) {
    return read(id, administrator, false);
  }

  /**
   * 저장소 내부의 실제 경로와 크기를 확인하고 파일 헤더에서 JPEG, PNG 또는 WebP 유형을 판별함.
   *
   * @param id 사진 자산 ID
   * @param administrator 유효한 관리자 세션으로 확인되어 비공개 사진 조회가 가능한지 여부
   * @param large 확대용을 요청하면 {@code true}, 기본 크기이면 {@code false}
   * @return 조회 가능한 가공 이미지의 실제 바이트와 미디어 형식
   * @throws ApiException 권한이 없거나 경로·크기·파일 형식 검사에 실패한 경우
   */
  public Image read(long id, boolean administrator, boolean large) {
    String key = photos.storageKey(id, administrator, large).orElseThrow(PhotoFileService::notFound);
    try {
      Path root = storage.toRealPath();
      // 정규화한 경로가 유효해도 심볼릭 링크를 따라 저장소 밖으로 나갈 수 있어 실제 경로를 다시 확인함.
      Path file = storage.resolve(key).normalize();
      if (!file.startsWith(storage)) throw notFound();
      file = file.toRealPath();
      if (!file.startsWith(root) || !Files.isRegularFile(file)) throw notFound();
      long length = Files.size(file);
      if (length == 0 || length > 10L * 1024 * 1024) throw notFound();
      byte[] bytes = Files.readAllBytes(file);
      MediaType media;
      if (bytes.length >= 3 && (bytes[0] & 255) == 0xff && (bytes[1] & 255) == 0xd8 && (bytes[2] & 255) == 0xff) {
        media = MediaType.IMAGE_JPEG;
      } else if (bytes.length >= 8 && java.util.Arrays.equals(java.util.Arrays.copyOf(bytes, 8),
          new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10})) {
        media = MediaType.IMAGE_PNG;
      } else if (bytes.length >= 12 && new String(bytes, 0, 4, java.nio.charset.StandardCharsets.US_ASCII).equals("RIFF")
          && new String(bytes, 8, 4, java.nio.charset.StandardCharsets.US_ASCII).equals("WEBP")) {
        media = MediaType.parseMediaType("image/webp");
      } else {
        throw notFound();
      }
      return new Image(bytes, media);
    } catch (IOException | SecurityException missing) {
      throw notFound();
    }
  }

  /**
   * 파일의 존재 여부나 내부 경로를 구분해 노출하지 않음.
   *
   * @return 404 사진 조회 오류
   */
  private static ApiException notFound() {
    return new ApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "사진을 찾을 수 없어요.");
  }

  /**
   * 응답 본문과 헤더에 사용할 이미지 데이터를 전달함.
   *
   * @param bytes 가공된 이미지의 바이트 배열
   * @param mediaType 파일 헤더에서 판별한 미디어 형식
   */
  public record Image(byte[] bytes, MediaType mediaType) {}
}
