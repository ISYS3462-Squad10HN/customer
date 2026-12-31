package io.roomscanner.customer.identity.adapters.out.image;

import com.luciad.imageio.webp.CompressionType;
import com.luciad.imageio.webp.WebPImageWriterSpi;
import com.luciad.imageio.webp.WebPWriteParam;
import io.roomscanner.customer.identity.application.AvatarPorts;
import io.roomscanner.customer.identity.application.AvatarPorts.AvatarConverter;
import io.roomscanner.customer.identity.application.AvatarRefused;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/**
 * Cuts the middle square out of a JPEG or PNG and stores it as a small WebP. Only the pixels are
 * kept, so the place and the camera in a photo's metadata are gone. The size is read before any
 * pixel, and only every n-th pixel of a large photo is decoded, so an upload cannot fill the
 * memory.
 */
public final class WebpAvatarConverter implements AvatarConverter {
  /** A 48-megapixel phone photo passes. */
  static final long MAX_PIXELS = 50_000_000;

  /** The limit for a JPEG that the decoder has to keep in memory: up to 6 bytes for each pixel. */
  static final long MAX_PIXELS_IN_MEMORY = 12_000_000;

  private static final int SIZE = AvatarPorts.SIZE;

  /**
   * As small as a photo gets before blocks show at the 96 pixels of the profile page, also on a
   * sharp screen. That is about 3 KB, because every picture is a row in the account's database.
   */
  private static final float QUALITY = 0.1f;

  /** The encoder's most thorough search. It takes a few milliseconds and saves about a tenth. */
  private static final int EFFORT = 6;

  /**
   * Every picture is converted on this one thread. The JPEG decoder can need 70 MB outside the Java
   * heap, and the C library keeps freed memory for the thread that used it. Pictures on the many
   * threads of a web server would therefore fill the container.
   */
  private final Executor thread =
      Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("avatar").factory());

  @Override
  public byte[] convert(byte[] upload) {
    try {
      return CompletableFuture.supplyAsync(() -> toWebp(upload), thread).join();
    } catch (CompletionException ex) {
      throw ex.getCause() instanceof RuntimeException cause ? cause : ex;
    }
  }

  private static byte[] toWebp(byte[] upload) {
    String format = format(upload);
    if (format == null) {
      throw refused(null);
    }
    var header = format.equals("jpeg") ? JpegHeader.of(upload) : new JpegHeader(1, true);
    BufferedImage square;
    try {
      square = middleSquare(format, upload, header.inOnePass() ? MAX_PIXELS : MAX_PIXELS_IN_MEMORY);
    } catch (IOException | RuntimeException ex) {
      // The JDK readers answer broken files with many kinds of exceptions.
      throw ex instanceof AvatarRefused refused ? refused : refused(ex);
    }
    return webp(upright(shrink(square), header.orientation()));
  }

  /** The file's own first bytes, because a name or a header can say anything. */
  private static String format(byte[] file) {
    if (file.length > 3 && file[0] == (byte) 0xFF && file[1] == (byte) 0xD8) {
      return "jpeg";
    }
    boolean png =
        file.length > 8
            && file[0] == (byte) 0x89
            && file[1] == 'P'
            && file[2] == 'N'
            && file[3] == 'G';
    return png ? "png" : null;
  }

  private static BufferedImage middleSquare(String format, byte[] upload, long maxPixels)
      throws IOException {
    ImageReader reader = ImageIO.getImageReadersByFormatName(format).next();
    try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(upload))) {
      reader.setInput(input, true, true);
      int width = reader.getWidth(0);
      int height = reader.getHeight(0);
      if ((long) width * height > maxPixels) {
        throw refused(null);
      }
      int side = Math.min(width, height);
      int step = Math.max(1, side / (2 * SIZE));
      var param = reader.getDefaultReadParam();
      param.setSourceRegion(new Rectangle((width - side) / 2, (height - side) / 2, side, side));
      param.setSourceSubsampling(step, step, 0, 0);
      return reader.read(0, param);
    } finally {
      reader.dispose();
    }
  }

  /** Halves the picture until one last step is left, so that fine detail does not flicker. */
  private static BufferedImage shrink(BufferedImage image) {
    BufferedImage current = image;
    int side = image.getWidth();
    while (side / 2 >= SIZE) {
      side /= 2;
      current = draw(current, side, new AffineTransform());
    }
    return current == image || side != SIZE ? draw(current, SIZE, new AffineTransform()) : current;
  }

  /** Turns a photo the way its camera was held. */
  private static BufferedImage upright(BufferedImage image, int orientation) {
    var turn = new AffineTransform();
    double middle = SIZE / 2.0;
    switch (orientation) {
      case 3, 4 -> turn.rotate(Math.PI, middle, middle);
      case 6, 7 -> turn.rotate(Math.PI / 2, middle, middle);
      case 5, 8 -> turn.rotate(-Math.PI / 2, middle, middle);
      default -> {}
    }
    if (orientation == 2 || orientation == 4 || orientation == 5 || orientation == 7) {
      turn.translate(SIZE, 0);
      turn.scale(-1, 1);
    }
    return turn.isIdentity() ? image : draw(image, SIZE, turn);
  }

  /** Transparent parts become white. */
  private static BufferedImage draw(BufferedImage image, int side, AffineTransform turn) {
    var target = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
    Graphics2D graphics = target.createGraphics();
    try {
      graphics.setColor(Color.WHITE);
      graphics.fillRect(0, 0, side, side);
      graphics.setRenderingHint(
          RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
      graphics.transform(turn);
      graphics.drawImage(image, 0, 0, side, side, null);
      return target;
    } finally {
      graphics.dispose();
    }
  }

  private static byte[] webp(BufferedImage image) {
    // Named here, because ImageIO does not look for plug-ins inside the service's jar.
    var writer = new WebPImageWriterSpi().createWriterInstance(null);
    var bytes = new ByteArrayOutputStream();
    try (var output = new MemoryCacheImageOutputStream(bytes)) {
      var param = new WebPWriteParam(Locale.ROOT);
      param.setCompressionType(CompressionType.Lossy);
      param.setCompressionQuality(QUALITY);
      param.setMethod(EFFORT);
      writer.setOutput(output);
      writer.write(null, new IIOImage(image, null, null), param);
    } catch (IOException ex) {
      throw new IllegalStateException("The picture could not be written", ex);
    } finally {
      writer.dispose();
    }
    return bytes.toByteArray();
  }

  private static AvatarRefused refused(Throwable cause) {
    return new AvatarRefused(AvatarRefused.Kind.UNREADABLE, cause);
  }
}
