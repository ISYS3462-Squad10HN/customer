package io.roomscanner.customer.identity.adapters.out.image;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.luciad.imageio.webp.WebPImageReaderSpi;
import io.roomscanner.customer.identity.application.AvatarPorts;
import io.roomscanner.customer.identity.application.AvatarRefused;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.junit.jupiter.api.Test;

/** Real pictures through the real encoder, read back as a browser would. */
class WebpAvatarConverterTest {
  private static final Color TOP_LEFT = Color.RED;
  private static final Color TOP_RIGHT = Color.GREEN;
  private static final Color BOTTOM_LEFT = Color.BLUE;
  private static final Color BOTTOM_RIGHT = Color.BLACK;

  private final WebpAvatarConverter converter = new WebpAvatarConverter();

  @Test
  void anyShapeBecomesTheMiddleSquareInTheContractSize() throws Exception {
    for (int[] size : new int[][] {{256, 256}, {640, 480}, {900, 1600}, {3000, 2000}, {40, 90}}) {
      for (String format : List.of("jpeg", "png")) {
        byte[] webp = converter.convert(file(corners(size[0], size[1]), format));

        assertThat(new String(webp, 0, 4, UTF_8) + new String(webp, 8, 4, UTF_8))
            .isEqualTo("RIFFWEBP");
        assertThat(webp.length).isBetween(1, AvatarPorts.MAX_IMAGE_BYTES);
        assertCorners(read(webp), TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT);
      }
    }
  }

  /** The eight ways to hold a camera. Each file is stored so that it is upright once turned. */
  @Test
  void aPhotoStandsTheWayItsCameraWasHeld() throws Exception {
    Color[][] shown = {
      {TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT},
      {TOP_RIGHT, TOP_LEFT, BOTTOM_RIGHT, BOTTOM_LEFT},
      {BOTTOM_RIGHT, BOTTOM_LEFT, TOP_RIGHT, TOP_LEFT},
      {BOTTOM_LEFT, BOTTOM_RIGHT, TOP_LEFT, TOP_RIGHT},
      {TOP_LEFT, BOTTOM_LEFT, TOP_RIGHT, BOTTOM_RIGHT},
      {BOTTOM_LEFT, TOP_LEFT, BOTTOM_RIGHT, TOP_RIGHT},
      {BOTTOM_RIGHT, TOP_RIGHT, BOTTOM_LEFT, TOP_LEFT},
      {TOP_RIGHT, BOTTOM_RIGHT, TOP_LEFT, BOTTOM_LEFT},
    };
    byte[] photo = file(corners(800, 600), "jpeg");
    for (int orientation = 1; orientation <= 8; orientation++) {
      for (boolean littleEndian : new boolean[] {true, false}) {
        byte[] webp = converter.convert(withOrientation(photo, orientation, littleEndian));
        Color[] corner = shown[orientation - 1];
        assertCorners(read(webp), corner[0], corner[1], corner[2], corner[3]);
        // Nothing of the photo's metadata, such as its place, is kept.
        assertThat(new String(webp, java.nio.charset.StandardCharsets.ISO_8859_1))
            .doesNotContain("Exif")
            .doesNotContain("EXIF");
      }
    }
  }

  @Test
  void brokenMetadataDoesNotStopAPhoto() throws Exception {
    byte[] photo = withOrientation(file(corners(300, 300), "jpeg"), 6, true);
    for (int cut : new int[] {14, 18, 22, 30}) {
      byte[] broken = photo.clone();
      Arrays.fill(broken, cut, 36, (byte) 0xFF);
      assertThat(converter.convert(broken)).isNotEmpty();
    }
    assertThat(Exif.orientation(new byte[] {(byte) 0xFF, (byte) 0xD8})).isEqualTo(1);
    assertThat(Exif.orientation(withOrientation(photo, 9, true))).isEqualTo(1);
  }

  @Test
  void transparentPartsBecomeWhite() throws Exception {
    byte[] webp =
        converter.convert(file(new BufferedImage(300, 300, BufferedImage.TYPE_INT_ARGB), "png"));
    assertClose(read(webp).getRGB(128, 128), Color.WHITE);
  }

  @Test
  void evenNoiseStaysBelowTheLimit() throws Exception {
    var noise = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
    var random = new Random(1);
    for (int i = 0; i < 256 * 256; i++) {
      noise.setRGB(i % 256, i / 256, random.nextInt());
    }
    assertThat(converter.convert(file(noise, "png")).length)
        .isLessThanOrEqualTo(AvatarPorts.MAX_IMAGE_BYTES);
  }

  @Test
  void refusesWhatIsNoPictureWithoutDecodingIt() throws Exception {
    byte[] png = file(corners(300, 300), "png");
    for (byte[] upload :
        List.of(
            new byte[0],
            "<svg xmlns='http://www.w3.org/2000/svg'/>".getBytes(UTF_8),
            file(corners(300, 300), "gif"),
            Arrays.copyOf(png, 60),
            new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0, 0, 0},
            // 100,000 by 100,000 pixels in a file of 45 bytes.
            hugePng(100_000, 100_000))) {
      assertThatThrownBy(() -> converter.convert(upload))
          .isInstanceOfSatisfying(
              AvatarRefused.class,
              ex -> assertThat(ex.kind()).isEqualTo(AvatarRefused.Kind.UNREADABLE));
    }
  }

  private static BufferedImage corners(int width, int height) {
    var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    Color[] colors = {TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT};
    for (int i = 0; i < 4; i++) {
      graphics.setColor(colors[i]);
      graphics.fillRect(i % 2 * width / 2, i / 2 * height / 2, width, height / 2 + 1);
    }
    graphics.dispose();
    return image;
  }

  private static byte[] file(BufferedImage image, String format) throws IOException {
    var bytes = new ByteArrayOutputStream();
    assertThat(ImageIO.write(image, format, bytes)).isTrue();
    return bytes.toByteArray();
  }

  /** Puts an Exif block with only the orientation before everything else in the file. */
  private static byte[] withOrientation(byte[] jpeg, int orientation, boolean littleEndian) {
    var tiff = ByteBuffer.allocate(26);
    if (littleEndian) {
      tiff.order(java.nio.ByteOrder.LITTLE_ENDIAN);
    }
    tiff.putShort((short) (littleEndian ? 0x4949 : 0x4D4D)).putShort((short) 42).putInt(8);
    tiff.putShort((short) 1).putShort((short) 0x0112).putShort((short) 3).putInt(1);
    tiff.putShort((short) orientation).putShort((short) 0).putInt(0);
    return ByteBuffer.allocate(jpeg.length + 36)
        .put(jpeg, 0, 2)
        .putShort((short) 0xFFE1)
        .putShort((short) 34)
        .put("Exif\0\0".getBytes(UTF_8))
        .put(tiff.array())
        .put(jpeg, 2, jpeg.length - 2)
        .array();
  }

  private static byte[] hugePng(int width, int height) {
    var header = ByteBuffer.allocate(17);
    header.put("IHDR".getBytes(UTF_8)).putInt(width).putInt(height).put(new byte[] {8, 2, 0, 0, 0});
    var crc = new java.util.zip.CRC32();
    crc.update(header.array());
    return ByteBuffer.allocate(45)
        .putLong(0x89504E470D0A1A0AL)
        .putInt(13)
        .put(header.array())
        .putInt((int) crc.getValue())
        .array();
  }

  private static BufferedImage read(byte[] webp) throws IOException {
    var reader = new WebPImageReaderSpi().createReaderInstance(null);
    try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(webp))) {
      reader.setInput(input);
      BufferedImage image = reader.read(0);
      assertThat(image.getWidth()).isEqualTo(256);
      assertThat(image.getHeight()).isEqualTo(256);
      return image;
    } finally {
      reader.dispose();
    }
  }

  private static void assertCorners(
      BufferedImage image, Color topLeft, Color topRight, Color bottomLeft, Color bottomRight) {
    assertClose(image.getRGB(40, 40), topLeft);
    assertClose(image.getRGB(215, 40), topRight);
    assertClose(image.getRGB(40, 215), bottomLeft);
    assertClose(image.getRGB(215, 215), bottomRight);
  }

  /** Lossy pictures change every colour a little. */
  private static void assertClose(int rgb, Color expected) {
    var actual = new Color(rgb);
    int distance =
        Math.abs(actual.getRed() - expected.getRed())
            + Math.abs(actual.getGreen() - expected.getGreen())
            + Math.abs(actual.getBlue() - expected.getBlue());
    assertThat(distance).as(actual + " for " + expected).isLessThan(60);
  }
}
