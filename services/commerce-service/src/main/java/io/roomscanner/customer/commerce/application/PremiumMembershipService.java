package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.Ids;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Profile("commerce")
public class PremiumMembershipService {
  public record Membership(String tier, String status, Instant startedAt, Instant validUntil) {}

  public record Checkout(UUID paymentId, String status, int amountUsd, String checkoutUrl) {}

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final CommerceStore repository;
  private final CommerceOutbox outbox;
  private final Clock clock;
  private final PremiumCheckoutDestination destination;
  private final BookingPaymentService payments;
  private final String publishableKey;

  @Value("${commerce.checkout.enabled:true}")
  private boolean checkoutEnabled = true;

  public PremiumMembershipService(
      JdbcTemplate jdbc,
      TransactionTemplate tx,
      CommerceStore repository,
      CommerceOutbox outbox,
      Clock clock,
      PremiumCheckoutDestination destination,
      BookingPaymentService payments,
      @Value("${commerce.stripe.publishable-key:}") String publishableKey) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.repository = repository;
    this.outbox = outbox;
    this.clock = clock;
    this.destination = destination;
    this.payments = payments;
    this.publishableKey = publishableKey;
  }

  public Membership read(UUID customer) {
    return jdbc
        .query(
            """
      select captured_at, valid_until from commerce_payment where customer_id=? and purpose='PREMIUM'
         and status='CAPTURED' order by valid_until desc limit 1
      """,
            (r, n) -> {
              var expires = r.getTimestamp("valid_until").toInstant();
              boolean active = clock.instant().isBefore(expires);
              return new Membership(
                  active ? "PREMIUM" : "STANDARD",
                  active ? "ACTIVE" : "EXPIRED",
                  r.getTimestamp("captured_at").toInstant(),
                  expires);
            },
            customer)
        .stream()
        .findFirst()
        .orElse(new Membership("STANDARD", "ACTIVE", null, null));
  }

  public Instant validUntil(UUID customer) {
    var membership = read(customer);
    return membership.tier().equals("PREMIUM") ? membership.validUntil() : null;
  }

  public boolean active(UUID customer) {
    return validUntil(customer) != null;
  }

  public Checkout checkout(UUID customer, String key, String returnPath) {
    if (returnPath == null || !returnPath.matches("/[a-zA-Z0-9][a-zA-Z0-9/_-]{0,255}"))
      throw new CommerceError(400, "VALIDATION_FAILED", "Use an internal return path.");
    destination.requireAvailable();
    UUID payment =
        tx.execute(
            ignored -> {
              UUID replay = repository.reserveKey(customer, "PREMIUM", key, returnPath);
              if (replay != null) return replay;
              CheckoutAdmission.requireOpen(checkoutEnabled);
              // The normal portal cannot create an unpaid attempt without usable sandbox card
              // input.
              // A known replay is returned above; a refused reservation rolls back with this
              // transaction.
              if (destination.normalOrigin() != null
                  && !payments.cardInputAvailable(publishableKey))
                throw new CommerceError(
                    409, "CARD_PAYMENTS_OFF", "Card payments are not available here.");
              expireDue();
              UUID candidate = Ids.next();
              int added =
                  jdbc.update(
                      """
          insert into commerce_payment(id,customer_id,purpose,currency,amount_minor,status)
            values(?,?,'PREMIUM','USD',10000,'REQUIRES_ACTION') on conflict do nothing
          """,
                      candidate,
                      customer);
              if (added == 0) {
                var waiting =
                    jdbc.queryForList(
                        """
            select id from commerce_payment where customer_id=? and purpose='PREMIUM' and status='REQUIRES_ACTION'
            """,
                        UUID.class,
                        customer);
                if (waiting.isEmpty())
                  throw new CommerceError(
                      409, "MEMBERSHIP_ACTIVE", "Check your existing Premium membership.");
                candidate = waiting.getFirst();
              }
              repository.bindKey(customer, "PREMIUM", key, candidate);
              return candidate;
            });
    return new Checkout(payment, "REQUIRES_ACTION", 100, destination.checkoutUrl(payment));
  }

  @Scheduled(fixedDelay = 60000)
  public void expireDue() {
    tx.executeWithoutResult(
        ignored -> {
          var now = Timestamp.from(clock.instant());
          var due =
              jdbc.queryForList(
                  """
        update commerce_payment set expired_at=? where purpose='PREMIUM' and status='CAPTURED'
          and expired_at is null and valid_until<=? returning customer_id,id
        """,
                  now,
                  now);
          for (var row : due) {
            UUID customer = (UUID) row.get("customer_id");
            outbox.enqueue(
                "MEMBERSHIP_EXPIRED",
                customer,
                row.get("id").toString(),
                "{\"customerId\":\"" + customer + "\"}");
          }
        });
  }
}
