package io.roomscanner.customer.identity.adapters.out.image;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Reads how the camera was held from a JPEG, which the JDK's reader ignores. */
final class Exif {
  private static final int START_OF_SCAN = 0xDA;
  private static final int APP1 = 0xE1;
  private static final int EXIF_HEADER = 0x45786966; // "Exif", then two zero bytes
  private static final int ORIENTATION = 0x0112;
  private static final int UPRIGHT = 1;

  private Exif() {}

  /** 1 to 8 as Exif defines them, or 1 when the file does not say or is broken there. */
  static int orientation(byte[] jpeg) {
    try {
      var file = ByteBuffer.wrap(jpeg);
      file.position(2);
      while ((file.get() & 0xFF) == 0xFF) {
        int marker = file.get() & 0xFF;
        if (marker == 0xFF) {
          file.position(file.position() - 1); // Fill bytes may come before a marker.
          continue;
        }
        if (marker == START_OF_SCAN) {
          return UPRIGHT;
        }
        int length = file.getShort() & 0xFFFF;
        int next = file.position() + length - 2;
        if (marker == APP1 && length > 16 && file.getInt(file.position()) == EXIF_HEADER) {
          return fromTiff(file.slice(file.position() + 6, length - 8));
        }
        file.position(next);
      }
      return UPRIGHT;
    } catch (BufferUnderflowException | IllegalArgumentException | IndexOutOfBoundsException ex) {
      return UPRIGHT;
    }
  }

  private static int fromTiff(ByteBuffer tiff) {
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
    return UPRIGHT;
  }
}
