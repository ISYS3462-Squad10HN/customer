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

  public record Attempt(UUID paymentId) {}

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final CommerceStore repository;
  private final CommerceOutbox outbox;
  private final Clock clock;

  @Value("${commerce.checkout.enabled:true}")
  private boolean checkoutEnabled = true;

  public PremiumMembershipService(
      JdbcTemplate jdbc,
      TransactionTemplate tx,
      CommerceStore repository,
      CommerceOutbox outbox,
      Clock clock) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.repository = repository;
    this.outbox = outbox;
    this.clock = clock;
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

  /** Looks up an existing attempt without reserving a key or creating a payment. */
  public Attempt attempt(UUID customer, String key) {
    if (key == null || key.isBlank() || key.length() < 16 || key.length() > 128)
      throw new CommerceError(400, "VALIDATION_FAILED", "Use a 16-128 character idempotency key.");
    return jdbc
        .query(
            """
        select p.id from commerce_booking_request r
        join commerce_payment p on p.id=r.target and p.customer_id=r.customer_id
        where r.customer_id=? and r.operation='PREMIUM' and r.request_key=? and p.purpose='PREMIUM'
        """,
            (row, n) -> new Attempt(row.getObject("id", UUID.class)),
            customer,
            key)
        .stream()
        .findFirst()
        .orElseThrow(
            () ->
                new CommerceError(
                    404, "CHECKOUT_NOT_FOUND", "No checkout was found for this attempt."));
  }

  public Checkout checkout(UUID customer, String key, String returnPath) {
    if (returnPath == null || !returnPath.matches("/[a-zA-Z0-9][a-zA-Z0-9/_-]{0,255}"))
      throw new CommerceError(400, "VALIDATION_FAILED", "Use an internal return path.");
    UUID payment =
        tx.execute(
            ignored -> {
              UUID replay = repository.reserveKey(customer, "PREMIUM", key, returnPath);
              if (replay != null) return replay;
              CheckoutAdmission.requireOpen(checkoutEnabled);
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
    return new Checkout(payment, "REQUIRES_ACTION", 100, "/account/premium?paymentId=" + payment);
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
