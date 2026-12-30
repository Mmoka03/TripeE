package com.tripee.backend.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.service.admin.PhotoImageStore;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

/** 원본 보존과 화면용 이미지 변환, 저장한 파일의 일괄 정리를 검증함. */
class PhotoImageStoreTest {
  @TempDir Path root;

  /** 원본 바이트는 보존하고 두 크기의 JPEG에는 회전 방향을 적용한 뒤 EXIF 정보를 제거하는지 확인함. */
  @Test
  void retainsOriginalButAppliesOrientationAndRemovesExifFromBothJpegs() throws IOException {
    var bytes = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(2400, 1200, BufferedImage.TYPE_INT_RGB), "jpeg", bytes);
    // 카메라의 EXIF 회전 값 6(시계 방향 90도)을 APP1에 기록함.
    var rotated = new ByteArrayOutputStream();
    rotated.write(HexFormat.of().parseHex(
        "ffd8ffe1002245786966000049492a0008000000010012010300010000000600000000000000"));
    rotated.write(bytes.toByteArray(), 2, bytes.size() - 2);
    var store = new PhotoImageStore(root);
    PhotoImageStore.Stored asset = store.save(
        new MockMultipartFile("file", "test.jpg", "image/jpeg", rotated.toByteArray()));
    assertThat(Files.readAllBytes(root.resolve(asset.originalKey()))).isEqualTo(rotated.toByteArray());
    checkJpeg(asset.panelKey(), 480, 960);
    checkJpeg(asset.largeKey(), 960, 1920);
    store.discard(asset);
    for (String key : new String[]{asset.panelKey(), asset.largeKey(), asset.originalKey()}) {
      assertThat(root.resolve(key)).doesNotExist();
    }
  }

  /** PNG를 JPEG로 선언하면 파일을 남기지 않고, 올바르게 등록한 작은 투명 이미지는 확대하지 않는지 확인함. */
  @Test
  void rejectsWrongMediaTypeAndNeverUpscalesSmallTransparentImages() throws IOException {
    var bytes = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(19, 35, BufferedImage.TYPE_INT_ARGB), "png", bytes);
    var store = new PhotoImageStore(root);
    assertThatThrownBy(() -> store.save(new MockMultipartFile("file", "test.jpg", "image/jpeg", bytes.toByteArray())))
        .isInstanceOf(ApiException.class);
    assertThat(root).isEmptyDirectory();
    PhotoImageStore.Stored asset = store.save(
        new MockMultipartFile("file", "test.png", "image/png", bytes.toByteArray()));
    checkJpeg(asset.panelKey(), 19, 35);
    checkJpeg(asset.largeKey(), 19, 35);
  }

  /**
   * 파일 헤더와 EXIF 식별자를 검사하고 JPEG를 다시 읽어 변환된 너비와 높이를 비교함.
   *
   * @param key 임시 저장소 안의 가공 이미지 키
   * @param width 방향 보정 후 기대하는 너비(픽셀)
   * @param height 방향 보정 후 기대하는 높이(픽셀)
   */
  private void checkJpeg(String key, int width, int height) throws IOException {
    Path file = root.resolve(key);
    assertThat(HexFormat.of().formatHex(Files.readAllBytes(file))).startsWith("ffd8").doesNotContain("457869660000");
    BufferedImage decoded = ImageIO.read(file.toFile());
    assertThat(decoded.getWidth()).isEqualTo(width);
    assertThat(decoded.getHeight()).isEqualTo(height);
  }
}
