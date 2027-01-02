package io.roomscanner.customer.notification.adapters.in;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import io.roomscanner.customer.notification.adapters.out.NotificationStore;
import io.roomscanner.customer.notification.application.Delivery.Item;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Gateway strips /api. Disabled until the verified session and eligibility ports are wired. */
@RestController
@RequestMapping("/notifications")
@ConditionalOnProperty(name = "notification.inbox.enabled", havingValue = "true")
public class NotificationController {
  public interface Sessions {
    /**
     * Resolve from verified credentials on the request thread. Recheck expiry/revocation on each
     * poll.
     */
    Supplier<UUID> current();
  }

  private final Sessions sessions;
  private final NotificationStore store;

  public NotificationController(Sessions sessions, NotificationStore store) {
    this.sessions = sessions;
    this.store = store;
  }

  private static UUID requireCustomer(Supplier<UUID> session) {
    UUID id = session.get();
    if (id == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    return id;
  }

  private static void requireSameCustomer(Supplier<UUID> session, UUID user) {
    if (!user.equals(session.get())) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
  }

  public record InboxPage(List<InboxItem> items, UUID nextCursor) {}

  public record InboxItem(
      @JsonUnwrapped Item item, @JsonInclude(JsonInclude.Include.NON_NULL) String searchPath) {
    static InboxItem from(Item item) {
      var event = item.event();
      if (event == null) return new InboxItem(item, null);
      // Country and cityCode are constrained by Delivery.Event. City is free text.
      return new InboxItem(
          item,
          "/search?city="
              + URLEncoder.encode(event.city(), StandardCharsets.UTF_8)
              + "&country="
              + event.country()
              + "&cityCode="
              + event.cityCode());
    }
  }

  @GetMapping
  public ResponseEntity<InboxPage> list(
      @RequestParam(required = false) UUID cursor, @RequestParam(defaultValue = "10") int limit) {
    var session = sessions.current();
    var user = requireCustomer(session);
    var page = store.inbox(user, cursor, limit);
    requireSameCustomer(session, user);
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(
            new InboxPage(page.items().stream().map(InboxItem::from).toList(), page.nextCursor()));
  }

  @GetMapping(value = "/stream", produces = "text/event-stream")
  public ResponseEntity<SseEmitter> stream(
      @RequestHeader(value = "Last-Event-ID", required = false) UUID last) {
    var session = sessions.current();
    UUID user = requireCustomer(session);
    final long after;
    try {
      after = last == null ? store.latest(user) : store.position(user, last);
    } catch (IllegalArgumentException unknownCursor) {
      requireSameCustomer(session, user);
      return ResponseEntity.status(HttpStatus.GONE).cacheControl(CacheControl.noStore()).build();
    }
    requireSameCustomer(session, user);
    var stream = new SseEmitter(60000L);
    AtomicBoolean closed = new AtomicBoolean();
    stream.onCompletion(() -> closed.set(true));
    stream.onTimeout(() -> closed.set(true));
    stream.onError(error -> closed.set(true));
    Thread.startVirtualThread(
        () -> {
          long cursor = after;
          try {
            if (last == null) stream.send(SseEmitter.event().comment("ready"));
            for (int tick = 0; tick < 55 && !closed.get() && user.equals(session.get()); tick++) {
              cursor =
                  store.push(
                      user,
                      cursor,
                      hint -> {
                        if (closed.get() || !user.equals(session.get()))
                          throw new IllegalStateException("Session ended");
                        try {
                          stream.send(
                              SseEmitter.event()
                                  .name("notification")
                                  .id(hint.notificationId().toString())
                                  .data(hint));
                        } catch (IOException error) {
                          throw new UncheckedIOException(error);
                        }
                      });
              if (tick % 15 == 0) stream.send(SseEmitter.event().comment("keepalive"));
              Thread.sleep(1000);
            }
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          } catch (IOException
              | RuntimeException disconnected) { // Close without publishing private error details.
          } finally {
            stream.complete();
          }
        });
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(stream);
  }

  @ExceptionHandler({
    io.roomscanner.customer.notification.application.Delivery.EligibilityUnavailable.class,
    org.springframework.dao.DataAccessException.class
  })
  ResponseEntity<ApiError> unavailable() {
    return error(
        HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE", "Inbox is temporarily unavailable.");
  }

  @ExceptionHandler(ResponseStatusException.class)
  ResponseEntity<ApiError> sessionFailure(ResponseStatusException failure) {
    if (failure.getStatusCode().value() == 401)
      return error(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Sign in to continue.");
    if (failure.getStatusCode().value() == 503) return unavailable();
    throw failure;
  }

  private record ApiError(String code, String message, String traceId) {}

  private static ResponseEntity<ApiError> error(HttpStatus status, String code, String message) {
    return ResponseEntity.status(status)
        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
        .cacheControl(CacheControl.noStore())
        .body(new ApiError(code, message, UUID.randomUUID().toString()));
  }

  @ExceptionHandler(IllegalArgumentException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  void invalidCursor() {}
}
