package io.roomscanner.customer.identity.adapters.out.image;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * What the JDK's reader does not tell about a JPEG.
 *
 * @param orientation how the camera was held, 1 to 8 as Exif defines them, or 1 when unknown
 * @param inOnePass whether the picture can be decoded line by line. Otherwise, as in a progressive
 *     JPEG, the decoder keeps all of it in memory, outside the Java heap.
 */
record JpegHeader(int orientation, boolean inOnePass) {
  private static final int BASELINE = 0xC0;
  private static final int EXTENDED = 0xC1;
  private static final int START_OF_SCAN = 0xDA;
  private static final int APP1 = 0xE1;
  private static final int EXIF_HEADER = 0x45786966; // "Exif", then two zero bytes
  private static final int ORIENTATION = 0x0112;
  private static final int UPRIGHT = 1;

  /** A header that is broken somewhere counts as one that needs the memory. */
  static JpegHeader of(byte[] jpeg) {
    int orientation = UPRIGHT;
    int components = -1;
    boolean exifSeen = false;
    try {
      var file = ByteBuffer.wrap(jpeg);
      file.position(2);
      while ((file.get() & 0xFF) == 0xFF) {
        int marker = file.get() & 0xFF;
        if (marker == 0xFF) {
          file.position(file.position() - 1); // Fill bytes may come before a marker.
          continue;
        }
        int length = file.getShort() & 0xFFFF;
        int start = file.position();
        if (marker == START_OF_SCAN) {
          // A first scan without every colour is followed by others.
          return new JpegHeader(orientation, (file.get(start) & 0xFF) == components);
        }
        if (marker == BASELINE || marker == EXTENDED) {
          components = file.get(start + 5) & 0xFF;
        }
        if (marker == APP1 && !exifSeen && length > 16 && file.getInt(start) == EXIF_HEADER) {
          exifSeen = true;
          orientation = fromTiff(file.slice(start + 6, length - 8));
        }
        file.position(start + length - 2);
      }
    } catch (BufferUnderflowException | IllegalArgumentException | IndexOutOfBoundsException ex) {
      // Cut off. The reader decides whether there is a picture in it.
    }
    return new JpegHeader(orientation, false);
  }

  private static int fromTiff(ByteBuffer tiff) {
    try {
      tiff.order(tiff.getShort(0) == 0x4949 ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
      int directory = tiff.getInt(4);
      int entries = tiff.getShort(directory) & 0xFFFF;
      for (int i = 0; i < entries; i++) {
        int entry = directory + 2 + 12 * i;
        if ((tiff.getShort(entry) & 0xFFFF) == ORIENTATION) {
          int value = tiff.getShort(entry + 8) & 0xFFFF;
          return value >= 1 && value <= 8 ? value : UPRIGHT;
        }
      }
    } catch (IndexOutOfBoundsException ex) {
      // Broken metadata does not stop a photo.
    }
    return UPRIGHT;
  }
}
