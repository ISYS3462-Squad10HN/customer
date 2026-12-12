package io.roomscanner.customer.identity.adapters.out.crypto;

import io.roomscanner.customer.identity.application.RegistrationPorts.SecretSealer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-256-GCM for small values at rest. Output is a version byte, a 12-byte random nonce and the
 * ciphertext with its 128-bit tag. The key comes from deployment configuration, never the repo.
 */
public final class AesGcmSecretSealer implements SecretSealer {
  private static final byte VERSION = 1;
  private static final int NONCE_BYTES = 12;
  private static final int TAG_BITS = 128;
  private final SecretKeySpec key;
  private final SecureRandom random;

  public AesGcmSecretSealer(byte[] key, SecureRandom random) {
    if (key == null || key.length != 32) {
      throw new IllegalArgumentException("Expected a 256-bit sealing key");
    }
    this.key = new SecretKeySpec(Arrays.copyOf(key, key.length), "AES");
    this.random = random;
  }

  @Override
  public byte[] seal(String plain) {
    byte[] nonce = new byte[NONCE_BYTES];
    random.nextBytes(nonce);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(new byte[] {VERSION});
      byte[] sealed = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
      return ByteBuffer.allocate(1 + NONCE_BYTES + sealed.length)
          .put(VERSION)
          .put(nonce)
          .put(sealed)
          .array();
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("Could not seal a value", ex);
    }
  }

  @Override
  public String open(byte[] sealed) {
    if (sealed == null || sealed.length <= 1 + NONCE_BYTES || sealed[0] != VERSION) {
      throw new IllegalArgumentException("Unrecognised sealed value");
    }
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, sealed, 1, NONCE_BYTES));
      cipher.updateAAD(new byte[] {VERSION});
      byte[] plain = cipher.doFinal(sealed, 1 + NONCE_BYTES, sealed.length - 1 - NONCE_BYTES);
      return new String(plain, StandardCharsets.UTF_8);
    } catch (GeneralSecurityException ex) {
      throw new IllegalArgumentException("Sealed value failed authentication", ex);
    }
  }
}
