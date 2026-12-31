package io.roomscanner.customer.identity.adapters.in.http;

import io.roomscanner.customer.identity.application.AvatarPorts.Avatars;
import io.roomscanner.customer.identity.application.ProfileFailure;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Serves the picture behind an {@code avatarUrl} (#102). The contract leaves its address open: a
 * client only follows the link that the profile or the upload returned. An image element cannot
 * send the access token, so the sealed, short-lived link is the proof.
 */
@RestController
@RequestMapping("/customers/avatars")
@ConditionalOnProperty(name = "roomscanner.identity.profile.enabled", havingValue = "true")
public final class AvatarController {
  private static final MediaType WEBP = MediaType.parseMediaType("image/webp");
  private final Avatars avatars;

  public AvatarController(Avatars avatars) {
    this.avatars = avatars;
  }

  @GetMapping("/{token}")
  public ResponseEntity<byte[]> read(@PathVariable String token) {
    // The same answer for a forged and an expired link, and for a picture that is gone.
    return avatars
        .open(token)
        .map(
            image ->
                ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .contentType(WEBP)
                    .header("X-Content-Type-Options", "nosniff")
                    .body(image))
        .orElseGet(() -> ResponseEntity.notFound().cacheControl(CacheControl.noStore()).build());
  }

  @ExceptionHandler(ProfileFailure.class)
  ResponseEntity<Void> failure() {
    return ResponseEntity.status(503).cacheControl(CacheControl.noStore()).build();
  }
}
