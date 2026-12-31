package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.application.HotelAccounts.SetupLink;
import io.roomscanner.customer.commerce.application.HotelAccounts.State;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

/** Gives each provider one payout account, which all its hotels share. */
public class PayoutAccountService {
  private static final Logger LOG = LoggerFactory.getLogger(PayoutAccountService.class);
  private final JdbcTemplate db;
  private final HotelAccounts accounts;

  public PayoutAccountService(JdbcTemplate db, HotelAccounts accounts) {
    this.db = db;
    this.accounts = accounts;
  }

  public record Setup(State state, SetupLink link) {}

  /** CP cannot pay this country. Nothing was created. */
  public static final class UnsupportedCountry extends RuntimeException {
    UnsupportedCountry() {
      super("Payouts are not available in this country");
    }
  }

  public State state(UUID providerId) {
    var account = saved(providerId);
    if (account.isEmpty() && isUnfinished(providerId))
      account = Optional.of(accounts.find(providerId).orElseThrow(PayoutAccountService::unknown));
    return account.map(accounts::state).orElse(State.NOT_STARTED);
  }

  public Setup setUp(UUID providerId, String countryCode, String contactEmail) {
    var account =
        saved(providerId).orElseGet(() -> openAlone(providerId, countryCode, contactEmail));
    var state = accounts.state(account);
    if (state == State.RESTRICTED)
      throw new IllegalStateException("A restricted payout account needs operator review");
    return new Setup(state, accounts.setupLink(account));
  }

  private static IllegalStateException unknown() {
    return new IllegalStateException("Payout account creation has an unknown result");
  }

  private Optional<String> saved(UUID providerId) {
    return db
        .queryForList(
            "select connected_account from commerce_hotel_account where provider_id=?",
            String.class,
            providerId)
        .stream()
        .findFirst();
  }

  private boolean isUnfinished(UUID providerId) {
    return !db.queryForList("select 1 from commerce_payout_setup where provider_id=?", providerId)
        .isEmpty();
  }

  /**
   * One instance at a time opens a provider's account. Otherwise a refusal here could clear an
   * attempt that another instance is still running, and the next one would create a second account.
   * The lock has its own connection, because the attempt must be saved before Stripe is asked.
   *
   * <p>Synchronized, so an instance never holds more than one such connection. Otherwise setups for
   * several providers could take the whole pool, and each would wait for a second connection.
   */
  private synchronized String openAlone(UUID providerId, String countryCode, String contactEmail) {
    return db.execute(
        (ConnectionCallback<String>)
            connection -> {
              connection.setAutoCommit(false);
              try {
                lock(connection, providerId);
                return saved(providerId)
                    .orElseGet(() -> open(providerId, countryCode, contactEmail));
              } finally {
                connection.rollback();
                connection.setAutoCommit(true);
              }
            });
  }

  private static void lock(Connection connection, UUID providerId) throws SQLException {
    try (var limit = connection.prepareStatement("set local lock_timeout='5s'");
        var lock =
            connection.prepareStatement("select pg_advisory_xact_lock(hashtextextended(?,0))")) {
      limit.execute();
      lock.setString(1, "payout-account:" + providerId);
      lock.execute();
    }
  }

  /** Looks in Stripe first, because a restored database can miss an account that exists there. */
  private String open(UUID providerId, String countryCode, String contactEmail) {
    var account =
        accounts.find(providerId).orElseGet(() -> create(providerId, countryCode, contactEmail));
    db.update(
        "insert into commerce_hotel_account(provider_id,connected_account) values(?,?) on conflict do nothing",
        providerId,
        account);
    finish(providerId);
    return saved(providerId).orElseThrow();
  }

  /** The attempt is saved first, so a lost reply continues it instead of starting a second one. */
  private String create(UUID providerId, String countryCode, String contactEmail) {
    if (!accounts.canPay(countryCode)) throw new UnsupportedCountry();
    boolean isFirstTry =
        db.update(
                "insert into commerce_payout_setup(provider_id,attempt) values(?,?) on conflict do nothing",
                providerId,
                UUID.randomUUID())
            == 1;
    try {
      return accounts.create(attempt(providerId), providerId, countryCode, contactEmail);
    } catch (HotelAccounts.Refused refused) {
      // A refused repeat says nothing about the first try, whose result is still unknown.
      if (isFirstTry) finish(providerId);
      throw refused;
    }
  }

  /** Stripe remembers a repeated request for 30 days. An older one needs a person. */
  private UUID attempt(UUID providerId) {
    return db
        .queryForList(
            "select attempt from commerce_payout_setup where provider_id=? and started_at > now() - interval '7 days'",
            UUID.class,
            providerId)
        .stream()
        .findFirst()
        .orElseThrow(
            () -> {
              LOG.error("Payout account creation needs a manual check, provider {}", providerId);
              return unknown();
            });
  }

  private void finish(UUID providerId) {
    db.update("delete from commerce_payout_setup where provider_id=?", providerId);
  }
}
