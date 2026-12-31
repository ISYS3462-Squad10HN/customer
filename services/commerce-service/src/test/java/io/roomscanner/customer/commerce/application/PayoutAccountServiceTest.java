package io.roomscanner.customer.commerce.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.zaxxer.hikari.HikariDataSource;
import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.application.HotelAccounts.SetupLink;
import io.roomscanner.customer.commerce.application.HotelAccounts.State;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

@ExtendWith(OutputCaptureExtension.class)
class PayoutAccountServiceTest extends CommerceDatabaseTest {
  private static final String EMAIL = "hotel-owner@example.com";
  private final UUID provider = Ids.next();
  private final HotelAccounts stripe = mock(HotelAccounts.class);
  private final PayoutAccountService accounts = new PayoutAccountService(jdbc, stripe);
  private final SetupLink link =
      new SetupLink("https://setup.example.com/link", Instant.parse("2027-01-05T09:05:01Z"));

  @BeforeEach
  void stripeAnswers() {
    when(stripe.canPay("AU")).thenReturn(true);
    when(stripe.state("acct_1")).thenReturn(State.ACTION_REQUIRED);
    when(stripe.setupLink("acct_1")).thenReturn(link);
  }

  private long rows(String table) {
    return jdbc.queryForObject("select count(*) from " + table, Long.class);
  }

  @Test
  void aStatusRequestNeverCreatesAnAccount() {
    assertThat(accounts.state(provider)).isEqualTo(State.NOT_STARTED);
    verifyNoInteractions(stripe);
    assertThat(rows("commerce_payout_setup")).isZero();
  }

  @Test
  void everyClickReusesTheProvidersOnlyAccount() {
    when(stripe.create(any(), eq(provider), eq("AU"), eq(EMAIL))).thenReturn("acct_1");

    var first = accounts.setUp(provider, "AU", EMAIL);
    accounts.setUp(provider, "AU", "changed@example.com");
    // The country is fixed once the account exists, even when the provider also owns hotels abroad.
    accounts.setUp(provider, "JP", EMAIL);

    assertThat(first).isEqualTo(new PayoutAccountService.Setup(State.ACTION_REQUIRED, link));
    assertThat(accounts.state(provider)).isEqualTo(State.ACTION_REQUIRED);
    verify(stripe, times(1)).create(any(), any(), any(), any());
    assertThat(rows("commerce_payout_setup")).isZero();
  }

  @Test
  void anAccountLinkedByAnOperatorIsReused() {
    jdbc.update("insert into commerce_hotel_account values(?,'acct_1')", provider);

    assertThat(accounts.setUp(provider, "KR", EMAIL).link()).isEqualTo(link);

    verify(stripe, never()).create(any(), any(), any(), any());
  }

  @Test
  void aCountryThatCannotBePaidCreatesNothing() {
    assertThatThrownBy(() -> accounts.setUp(provider, "KR", EMAIL))
        .isInstanceOf(PayoutAccountService.UnsupportedCountry.class);

    verify(stripe).find(provider);
    verify(stripe, never()).create(any(), any(), any(), any());
    assertThat(rows("commerce_payout_setup")).isZero();
  }

  @Test
  void aLostCreationReplyIsRecoveredByReading() {
    when(stripe.create(any(), any(), any(), any())).thenThrow(new IllegalStateException("lost"));
    assertThatThrownBy(() -> accounts.setUp(provider, "AU", EMAIL))
        .isInstanceOf(IllegalStateException.class);
    when(stripe.find(provider)).thenReturn(Optional.of("acct_1"));

    assertThat(accounts.setUp(provider, "AU", EMAIL).link()).isEqualTo(link);

    verify(stripe, times(1)).create(any(), any(), any(), any());
    assertThat(rows("commerce_payout_setup")).isZero();
  }

  @Test
  void anAttemptThatIsNotFoundContinuesUnderTheSameAttemptId() {
    when(stripe.create(any(), any(), any(), any()))
        .thenThrow(new IllegalStateException("lost"))
        .thenReturn("acct_1");
    assertThatThrownBy(() -> accounts.setUp(provider, "AU", EMAIL))
        .isInstanceOf(IllegalStateException.class);
    when(stripe.find(provider)).thenReturn(Optional.empty());

    accounts.setUp(provider, "AU", EMAIL);

    assertThat(attempts()).hasSize(2).allMatch(attempts().getFirst()::equals);
  }

  /** The synthetic recovery check for an unknown result that outlives Stripe's own memory. */
  @Test
  void anUnknownResultOlderThanAWeekWaitsForAPerson(CapturedOutput output) {
    when(stripe.create(any(), any(), any(), any())).thenThrow(new IllegalStateException("lost"));
    assertThatThrownBy(() -> accounts.setUp(provider, "AU", EMAIL))
        .isInstanceOf(IllegalStateException.class);
    jdbc.update("update commerce_payout_setup set started_at=now() - interval '8 days'");

    assertThatThrownBy(() -> accounts.setUp(provider, "AU", EMAIL))
        .hasMessageContaining("unknown result");
    assertThatThrownBy(() -> accounts.state(provider)).hasMessageContaining("unknown result");

    verify(stripe, times(1)).create(any(), any(), any(), any());
    assertThat(output.getAll())
        .contains("needs a manual check, provider " + provider)
        .doesNotContain(EMAIL);

    // The operator found the account in Stripe and linked it.
    jdbc.update("insert into commerce_hotel_account values(?,'acct_1')", provider);
    assertThat(accounts.setUp(provider, "AU", EMAIL).link()).isEqualTo(link);
    verify(stripe, times(1)).create(any(), any(), any(), any());
  }

  /** Runs the operator's file the way psql does, with its quoted variables filled in. */
  private int closeAttempt(UUID attempt, String outcome, String evidence) throws Exception {
    var sql =
        new ClassPathResource("db/operations/close-payout-attempt.sql")
            .getContentAsString(StandardCharsets.UTF_8);
    var values =
        Map.of(
            "provider",
            provider.toString(),
            "attempt",
            attempt.toString(),
            "outcome",
            outcome,
            "closed_by",
            "operator",
            "checked_by",
            "second person",
            "evidence",
            evidence);
    for (var value : values.entrySet())
      sql = sql.replace(":'" + value.getKey() + "'", "'" + value.getValue() + "'");
    return jdbc.update(sql);
  }

  private UUID attemptWithAnUnknownResult(String age) {
    when(stripe.create(any(), any(), any(), any())).thenThrow(new IllegalStateException("lost"));
    assertThatThrownBy(() -> accounts.setUp(provider, "AU", EMAIL))
        .isInstanceOf(IllegalStateException.class);
    return jdbc.queryForObject(
        "update commerce_payout_setup set started_at=now()-cast(? as interval) where provider_id=? returning attempt",
        UUID.class,
        age,
        provider);
  }

  @Test
  void anAttemptProvenNotCreatedIsRecordedBeforeANewOneStarts() throws Exception {
    var original = attemptWithAnUnknownResult("8 days");

    assertThat(closeAttempt(original, "NOT_CREATED", "request log")).isOne();
    assertThat(closeAttempt(original, "NOT_CREATED", "again")).isZero();

    assertThat(
            jdbc.queryForMap(
                "select * from commerce_payout_setup_closed where provider_id=?", provider))
        .containsEntry("attempt", original)
        .containsEntry("outcome", "NOT_CREATED")
        .containsEntry("closed_by", "operator")
        .containsEntry("checked_by", "second person")
        .containsEntry("evidence", "request log");
    reset(stripe);
    stripeAnswers();
    var next = ArgumentCaptor.forClass(UUID.class);
    when(stripe.create(next.capture(), any(), any(), any())).thenReturn("acct_1");
    assertThat(accounts.setUp(provider, "AU", EMAIL).link()).isEqualTo(link);
    assertThat(next.getValue()).isNotEqualTo(original);
  }

  @Test
  void anAttemptCannotBeClosedEarlyOrAgainstTheEvidence() throws Exception {
    var recent = attemptWithAnUnknownResult("6 days");
    assertThat(closeAttempt(recent, "NOT_CREATED", "too early")).isZero();
    jdbc.update("update commerce_payout_setup set started_at=now()-interval '8 days'");
    assertThat(closeAttempt(UUID.randomUUID(), "NOT_CREATED", "another attempt")).isZero();
    assertThat(closeAttempt(recent, "LINKED", "no account is linked")).isZero();
    assertThatThrownBy(() -> closeAttempt(recent, "NOT_CREATED", " "))
        .isInstanceOf(DataIntegrityViolationException.class);

    jdbc.update("insert into commerce_hotel_account values(?,'acct_1')", provider);
    assertThat(closeAttempt(recent, "NOT_CREATED", "an account is linked")).isZero();
    assertThat(closeAttempt(recent, "LINKED", "acct_1 names this provider")).isOne();
  }

  @Test
  void anUnknownResultIsNeverReportedAsNotStarted() {
    when(stripe.create(any(), any(), any(), any())).thenThrow(new IllegalStateException("lost"));
    assertThatThrownBy(() -> accounts.setUp(provider, "AU", EMAIL))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> accounts.state(provider)).hasMessageContaining("unknown result");

    when(stripe.find(provider)).thenReturn(Optional.of("acct_1"));
    assertThat(accounts.state(provider)).isEqualTo(State.ACTION_REQUIRED);
  }

  @Test
  void aFirstRequestReusesAnAccountThatOnlyStripeRemembers() {
    when(stripe.find(provider)).thenReturn(Optional.of("acct_1"));

    assertThat(accounts.setUp(provider, "KR", EMAIL).link()).isEqualTo(link);
    assertThat(accounts.setUp(provider, "JP", EMAIL).link()).isEqualTo(link);
    assertThat(rows("commerce_hotel_account")).isOne();
    verify(stripe).find(provider);
    verify(stripe, never()).canPay(any());
    verify(stripe, never()).create(any(), any(), any(), any());
  }

  @Test
  void aRecoveredRestrictedAccountStaysLinkedUntilAnOperatorReviewsIt() {
    when(stripe.find(provider)).thenReturn(Optional.of("acct_1"));
    when(stripe.state("acct_1")).thenReturn(State.RESTRICTED);

    assertThatThrownBy(() -> accounts.setUp(provider, "AU", EMAIL))
        .isInstanceOf(IllegalStateException.class);
    assertThat(accounts.state(provider)).isEqualTo(State.RESTRICTED);
    assertThatThrownBy(() -> accounts.setUp(provider, "AU", EMAIL))
        .isInstanceOf(IllegalStateException.class);
    assertThat(rows("commerce_hotel_account")).isOne();
    verify(stripe).find(provider);
    verify(stripe, never()).setupLink(any());
    verify(stripe, never()).create(any(), any(), any(), any());
  }

  @Test
  void aRequestThatWaitedForAnotherInstanceUsesItsAccount() throws Exception {
    when(stripe.create(any(), any(), any(), any())).thenAnswer(once -> whileAnotherWaits("acct_1"));

    var links = twoInstancesAtOnce();

    assertThat(links).containsExactly("acct_1", "acct_1");
    verify(stripe, times(1)).create(any(), any(), any(), any());
    assertThat(rows("commerce_payout_setup")).isZero();
  }

  @Test
  void aRefusalNeverClearsAnAttemptThatAnotherInstanceIsStillRunning() throws Exception {
    var running = new AtomicInteger();
    var mostAtOnce = new AtomicInteger();
    var isFirst = new AtomicBoolean(true);
    when(stripe.create(any(), any(), any(), any()))
        .thenAnswer(
            call -> {
              mostAtOnce.accumulateAndGet(running.incrementAndGet(), Math::max);
              try {
                if (isFirst.getAndSet(false)) {
                  whileAnotherWaits(null, () -> running.get() > 1);
                  throw new HotelAccounts.Refused();
                }
                return "acct_1";
              } finally {
                running.decrementAndGet();
              }
            });

    var results = twoInstancesAtOnce();
    accounts.setUp(provider, "AU", EMAIL);

    assertThat(mostAtOnce).hasValue(1);
    assertThat(results).containsExactlyInAnyOrder("Refused", "acct_1");
    assertThat(attempts()).hasSize(2).doesNotHaveDuplicates();
  }

  @Test
  void aRequestDoesNotWaitForeverForAnotherInstance() throws Exception {
    try (var other = jdbc.getDataSource().getConnection();
        var lock = other.prepareStatement("select pg_advisory_xact_lock(hashtextextended(?,0))")) {
      other.setAutoCommit(false);
      lock.setString(1, "payout-account:" + provider);
      lock.execute();
      assertThatThrownBy(() -> accounts.setUp(provider, "AU", EMAIL))
          .isInstanceOf(DataAccessException.class);
      other.rollback();
    }
    verify(stripe, never()).create(any(), any(), any(), any());
  }

  /** An attempt holds one connection for its lock and needs another one for each save. */
  @Test
  void moreProvidersThanConnectionsCanSetUpAtOnce() throws Exception {
    when(stripe.create(any(), any(), any(), any()))
        .thenAnswer(call -> "acct_" + call.getArgument(1).toString().replace("-", ""));
    try (var small = new HikariDataSource();
        var threads = Executors.newFixedThreadPool(12)) {
      small.setDataSource(jdbc.getDataSource());
      small.setMaximumPoolSize(3);
      small.setConnectionTimeout(3000);
      var service = new PayoutAccountService(new JdbcTemplate(small), stripe);
      Callable<PayoutAccountService.Setup> setUp = () -> service.setUp(Ids.next(), "AU", EMAIL);

      for (var result : threads.invokeAll(Collections.nCopies(12, setUp))) result.get();
    }
    assertThat(rows("commerce_hotel_account")).isEqualTo(12);
    assertThat(rows("commerce_payout_setup")).isZero();
  }

  /** Each result is the saved account, or the name of the failure. */
  private List<String> twoInstancesAtOnce() throws Exception {
    Callable<String> instance =
        () -> {
          try {
            new PayoutAccountService(jdbc, stripe).setUp(provider, "AU", EMAIL);
            return jdbc.queryForObject(
                "select connected_account from commerce_hotel_account where provider_id=?",
                String.class,
                provider);
          } catch (RuntimeException failed) {
            return failed.getClass().getSimpleName();
          }
        };
    try (var threads = Executors.newFixedThreadPool(2)) {
      var results = new ArrayList<String>();
      for (var result : threads.invokeAll(List.of(instance, instance))) results.add(result.get());
      return results;
    }
  }

  private String whileAnotherWaits(String answer) throws InterruptedException {
    return whileAnotherWaits(answer, () -> false);
  }

  /** Answers when the other instance waits for its turn, or has overtaken this one. */
  private String whileAnotherWaits(String answer, BooleanSupplier isOvertaken)
      throws InterruptedException {
    var giveUp = Instant.now().plusSeconds(4);
    while (Instant.now().isBefore(giveUp)
        && !isOvertaken.getAsBoolean()
        && jdbc.queryForObject(
                "select count(*) from pg_locks where locktype='advisory' and not granted",
                Long.class)
            == 0) Thread.sleep(20);
    return answer;
  }

  @Test
  void aRefusedRepeatKeepsTheUnknownFirstAttempt() {
    when(stripe.create(any(), any(), any(), any()))
        .thenThrow(new IllegalStateException("lost"))
        .thenThrow(new HotelAccounts.Refused())
        .thenReturn("acct_1");
    for (var email : new String[] {EMAIL, "wrong@example.com"})
      assertThatThrownBy(() -> accounts.setUp(provider, "AU", email))
          .isInstanceOf(RuntimeException.class);

    accounts.setUp(provider, "AU", EMAIL);

    assertThat(attempts()).hasSize(3).allMatch(attempts().getFirst()::equals);
  }

  @Test
  void aDefinitiveRefusalLetsTheNextRequestStartAgain() {
    when(stripe.create(any(), any(), any(), any()))
        .thenThrow(new HotelAccounts.Refused())
        .thenReturn("acct_1");
    assertThatThrownBy(() -> accounts.setUp(provider, "AU", "wrong@example.com"))
        .isInstanceOf(HotelAccounts.Refused.class);

    accounts.setUp(provider, "AU", EMAIL);

    assertThat(attempts()).hasSize(2).doesNotHaveDuplicates();
  }

  private List<UUID> attempts() {
    var attempt = ArgumentCaptor.forClass(UUID.class);
    verify(stripe, atLeastOnce()).create(attempt.capture(), any(), any(), any());
    return attempt.getAllValues();
  }
}
