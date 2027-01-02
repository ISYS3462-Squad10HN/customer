package io.roomscanner.customer.notification.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Internal projections only. Producers own business decisions and stable intent IDs. */
public final class Delivery {
  private Delivery() {}

  public enum Kind {
    ACTIVATION(false, true, "Activate your RoomScanner account"),
    BOOKING_CONFIRMED(true, true, "Your booking is confirmed"),
    BOOKING_CANCELLED(true, false, "Your booking was cancelled"),
    REFUND_COMPLETED(true, false, "Your refund is complete"),
    MEMBERSHIP_EXPIRED(true, false, "Your Premium membership has expired"),
    EVENT_ROOMS_SUGGESTED(true, false, "Stays near your saved event");
    public final boolean inbox, mail;
    public final String title;

    Kind(boolean inbox, boolean mail, String title) {
      this.inbox = inbox;
      this.mail = mail;
      this.title = title;
    }
  }

  public record Event(
      UUID eventId,
      String name,
      String city,
      String country,
      String cityCode,
      LocalDate startDate) {
    public Event {
      Objects.requireNonNull(eventId);
      Objects.requireNonNull(startDate);
      if (name.isBlank()
          || city.isBlank()
          || !cityCode.matches("[A-Z]{2}-[A-Z]{3}")
          || !cityCode.substring(0, 2).equals(country))
        throw new IllegalArgumentException("Invalid event");
    }
  }

  public record Provider(
      UUID providerId,
      String accommodationProviderName,
      String name,
      String type,
      String logoUrl,
      BigDecimal pricePerNight,
      BigDecimal overallRating) {
    public Provider {
      Objects.requireNonNull(providerId);
      if (name.isBlank()
          || accommodationProviderName.isBlank()
          || !List.of("HOTEL", "RESORT", "MOTEL_HOSTEL", "HOMESTAY").contains(type)
          || pricePerNight.signum() < 0
          || pricePerNight.stripTrailingZeros().scale() > 2
          || (overallRating != null
              && (overallRating.compareTo(BigDecimal.ONE) < 0
                  || overallRating.compareTo(BigDecimal.valueOf(5)) > 0)))
        throw new IllegalArgumentException("Invalid provider");
      // JSON producers can change decimal scale on replay. Preserve exact values and rank.
      pricePerNight = pricePerNight.stripTrailingZeros();
      if (overallRating != null) overallRating = overallRating.stripTrailingZeros();
    }
  }

  public record Intent(
      UUID recipient,
      UUID intentId,
      Kind kind,
      UUID bookingId,
      Event event,
      List<Provider> topProviders,
      Boolean expiryEmailEnabled) {
    public Intent(
        UUID recipient,
        UUID intentId,
        Kind kind,
        UUID bookingId,
        Event event,
        List<Provider> topProviders) {
      this(recipient, intentId, kind, bookingId, event, topProviders, null);
    }

    /** Commerce supplies the expiry email preference. Missing consent never queues extra mail. */
    public boolean needsMail() {
      return kind.mail || Boolean.TRUE.equals(expiryEmailEnabled);
    }

    public Intent {
      if (expiryEmailEnabled != null && kind != Kind.MEMBERSHIP_EXPIRED)
        throw new IllegalArgumentException("Expiry preference on unrelated notification");
      if (kind == Kind.MEMBERSHIP_EXPIRED)
        expiryEmailEnabled = Boolean.TRUE.equals(expiryEmailEnabled);
      Objects.requireNonNull(recipient);
      Objects.requireNonNull(intentId);
      Objects.requireNonNull(kind);
      topProviders = List.copyOf(topProviders);
      boolean booking =
          kind == Kind.BOOKING_CONFIRMED
              || kind == Kind.BOOKING_CANCELLED
              || kind == Kind.REFUND_COMPLETED;
      if (booking != (bookingId != null)
          || (kind == Kind.EVENT_ROOMS_SUGGESTED) != (event != null)
          || (event == null && !topProviders.isEmpty())
          || topProviders.size() > 2
          || topProviders.stream().map(Provider::providerId).distinct().count()
              != topProviders.size()) throw new IllegalArgumentException("Invalid delivery intent");
    }
  }

  public record Item(
      UUID notificationId,
      Kind type,
      String title,
      Instant createdAt,
      boolean read,
      UUID bookingId,
      Event event,
      List<Provider> topProviders) {}

  public record Page(List<Item> items, UUID nextCursor) {}

  public record Hint(UUID notificationId, Kind type) {}

  public static final class EligibilityUnavailable extends RuntimeException {}

  public interface Eligibility {
    /**
     * Recheck current membership, favourite and event status. Throw when verification is
     * unavailable using EligibilityUnavailable so unrelated booking updates can still be read.
     */
    boolean eligible(UUID recipient, UUID eventId, UUID correlationId);
  }

  public enum MailResult {
    ACCEPTED,
    RETRY,
    FAILED
  }

  @FunctionalInterface
  public interface VerifiedMailbox {
    /**
     * Resolve the recipient's current, verified Identity mailbox without a local cache. Use at most
     * the remaining attempt budget, bound each I/O operation, and honor cancellation. Return empty
     * only for an absent verified mailbox; signal a timeout or temporary outage as an exception.
     */
    java.util.Optional<String> resolve(UUID recipient, java.time.Duration remaining);
  }

  public interface TimedRelay extends Relay {
    MailResult sendWithin(
        UUID recipient, UUID intentId, Kind template, UUID bookingId, java.time.Duration remaining);

    @Override
    default MailResult send(UUID recipient, UUID intentId, Kind template, UUID bookingId) {
      return sendWithin(recipient, intentId, template, bookingId, java.time.Duration.ofSeconds(60));
    }
  }

  public interface Relay {
    /**
     * Resolve the verified recipient privately at delivery time. Identity owns activation and
     * recovery.
     */
    MailResult send(UUID recipient, UUID intentId, Kind template, UUID bookingId);
  }
}
