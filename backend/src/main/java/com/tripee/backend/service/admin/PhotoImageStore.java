package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;

/** 원본은 비공개로 보존하고, 화면에 사용할 두 크기만 메타데이터 없이 다시 인코딩함. */
public final class PhotoImageStore {
  private final Path storage;
  /** 화면용 사진 두 장과 원본의 저장 키, 원본 바이트의 해시를 묶어 전달함. */
  public record Stored(String panelKey, String largeKey, String originalKey, String sha256) {}

  public PhotoImageStore(Path storage) {
    this.storage = storage.toAbsolutePath().normalize();
  }

  /** 원본을 보존하고 방향을 보정한 두 크기의 JPEG를 생성하며 저장 실패 시 생성 파일을 정리함. */
  public Stored save(MultipartFile file) {
    if (file.isEmpty() || file.getSize() > 10L * 1024 * 1024) {
      throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE", "사진 크기를 확인해 주세요.");
    }
    byte[] bytes;
    try {
      bytes = file.getBytes();
    } catch (IOException error) {
      throw storageError();
    }
    BufferedImage image = decode(bytes, file.getContentType());
    String id = UUID.randomUUID().toString();
    var stored = new Stored("display/" + id + ".jpg", "large/" + id + ".jpg",
        "originals/" + id, digest(bytes));
    try {
      int orientation = orientation(bytes);
      Files.write(destination(stored.originalKey()), bytes, StandardOpenOption.CREATE_NEW);
      render(image, orientation, 960, 0.82f, destination(stored.panelKey()));
      render(image, orientation, 1920, 0.85f, destination(stored.largeKey()));
      return stored;
    } catch (IOException | RuntimeException failure) {
      discard(stored, failure);
      throw storageError();
    } finally {
      image.flush();
    }
  }

  /** 저장할 상위 디렉터리를 만들고 실제 경로가 사진 저장소 안에 있는지 검사함. */
  private Path destination(String key) throws IOException {
    Path path = storage.resolve(key);
    Files.createDirectories(path.getParent());
    if (!path.getParent().toRealPath().startsWith(storage.toRealPath())) throw new IOException();
    return path;
  }

  /** 등록되지 않은 사진의 원본과 두 크기의 가공 파일을 정리함. */
  public void discard(Stored stored) {
    discard(stored, null);
  }

  /** 각 파일의 삭제를 개별적으로 시도하고 정리 중 오류가 나면 최초 실패의 부가 예외로 남김. */
  void discard(Stored stored, Throwable failure) {
    if (stored == null) return;
    for (String key : new String[]{stored.panelKey(),stored.largeKey(),stored.originalKey()}) {
      try {
        Path path = storage.resolve(key).normalize();
        if (path.startsWith(storage) && Files.isDirectory(path.getParent())
            && path.getParent().toRealPath().startsWith(storage.toRealPath())) Files.deleteIfExists(path);
      } catch (IOException | SecurityException error) {
        if (failure != null) failure.addSuppressed(error);
        LoggerFactory.getLogger(PhotoImageStore.class).warn("사진 임시 파일 정리에 실패함");
      }
    }
  }

  private static String digest(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  /** 선언한 형식을 실제 이미지 형식과 대조하고 전체 픽셀 수를 제한한 뒤 첫 이미지를 읽음. */
  private static BufferedImage decode(byte[] bytes, String declared) {
    try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
      Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
      if (!readers.hasNext()) throw unsupported();
      ImageReader reader = readers.next();
      try {
        reader.setInput(input, true, true);
        String format = reader.getFormatName().toLowerCase(Locale.ROOT);
        if (format.equals("jpg")) format = "jpeg";
        if (!Set.of("jpeg","png","webp").contains(format)
            || !("image/"+format).equalsIgnoreCase(declared)) throw unsupported();
        int w = reader.getWidth(0), h = reader.getHeight(0);
        if (w <= 0 || h <= 0 || (long) w * h > 40_000_000L) {
          throw ApiException.validation("/file", "사진 해상도를 확인해 주세요.");
        }
        BufferedImage image = reader.read(0);
        if (image == null) throw unsupported();
        return image;
      } finally {
        reader.dispose();
      }
    } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException invalid) {
      throw unsupported();
    }
  }

  /** 원본보다 확대하지 않고 긴 변을 제한하며 방향과 반전을 적용해 메타데이터 없는 JPEG를 기록함. */
  private static void render(BufferedImage image, int orientation, int limit, float quality, Path path) throws IOException {
    double ratio = Math.min(1d, (double)limit / Math.max(image.getWidth(), image.getHeight()));
    int w = Math.max(1, (int)Math.round(image.getWidth()*ratio));
    int h = Math.max(1, (int)Math.round(image.getHeight()*ratio));
    AffineTransform transform = switch (orientation) {
      case 2 -> new AffineTransform(-1, 0, 0, 1, w, 0);
      case 3 -> new AffineTransform(-1, 0, 0, -1, w, h);
      case 4 -> new AffineTransform(1, 0, 0, -1, 0, h);
      case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
      case 6 -> new AffineTransform(0, 1, -1, 0, h, 0);
      case 7 -> new AffineTransform(0, -1, -1, 0, h, w);
      case 8 -> new AffineTransform(0, -1, 1, 0, 0, w);
      default -> new AffineTransform();
    };
    BufferedImage target = new BufferedImage(
        orientation >= 5 ? h : w, orientation >= 5 ? w : h, BufferedImage.TYPE_INT_RGB);
    Graphics2D graphics = target.createGraphics();
    try {
      graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
      graphics.transform(transform);
      graphics.drawImage(image, 0, 0, w, h, Color.WHITE, null);
    } finally {
      graphics.dispose();
    }
    ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
    try (OutputStream stream = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW);
         var output = new MemoryCacheImageOutputStream(stream)) {
      writer.setOutput(output);
      ImageWriteParam options = writer.getDefaultWriteParam();
      options.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
      options.setCompressionQuality(quality);
      writer.write(null, new IIOImage(target,null,null),options);
    } finally {
      writer.dispose();
      target.flush();
    }
  }

  /** JPEG APP1, PNG eXIf, WebP EXIF의 첫 TIFF 디렉터리에서 방향을 읽고 유효한 값이 없으면 기본 방향을 반환함. */
  static int orientation(byte[] b) {
    if (b.length < 12) return 1;
    ByteBuffer data = ByteBuffer.wrap(b);
    boolean jpeg = data.getShort(0) == (short)0xffd8;
    boolean png = data.getInt(0) == 0x89504e47;
    int pos = jpeg ? 2 : png ? 8 : 12;
    while (pos <= b.length - 8) {
      int tag = jpeg ? Short.toUnsignedInt(data.getShort(pos)) : data.getInt(pos+(png?4:0));
      if (jpeg && (tag == 0xffda || tag == 0xffd9)) break;
      int length = jpeg ? Short.toUnsignedInt(data.getShort(pos+2))-2
          : png ? data.getInt(pos) : Integer.reverseBytes(data.getInt(pos+4));
      int start = pos + (jpeg ? 4 : 8);
      if (length < 0 || length > b.length-start) break;
      int end = start+length;
      if (tag == 0xffe1 || tag == 0x65584966 || tag == 0x45584946) {
        if (length >= 6 && data.getInt(start)==0x45786966 && data.getShort(start+4)==0) start+=6;
        if (end-start >= 8) {
          ByteBuffer tiff = ByteBuffer.wrap(b,start,end-start).slice();
          if (tiff.getShort(0)==0x4949) tiff.order(ByteOrder.LITTLE_ENDIAN);
          if (tiff.getShort(2)==42) {
            int offset=tiff.getInt(4);
            if (offset<8 || offset>tiff.limit()-2) return 1;
            int count=Short.toUnsignedInt(tiff.getShort(offset));
            for (int i=0, at=offset+2; i<count && at<=tiff.limit()-12; i++,at+=12) {
              if (tiff.getShort(at)==0x112 && tiff.getShort(at+2)==3 && tiff.getInt(at+4)==1) {
                int value=tiff.getShort(at+8);
                return value>=1 && value<=8 ? value : 1;
              }
            }
          }
        }
      }
      pos = end + (jpeg ? 0 : png ? 4 : length%2);
    }
    return 1;
  }

  private static ApiException unsupported() {
    return new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", "지원하지 않는 사진 형식입니다.");
  }
  private static ApiException storageError() {
    return new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "사진을 저장할 수 없습니다.");
  }
}
