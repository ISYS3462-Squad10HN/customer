package io.roomscanner.customer.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.identity.adapters.out.crypto.AesGcmSecretSealer;
import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.application.AccountMovePorts.Move;
import io.roomscanner.customer.identity.application.AvatarPorts.AvatarConverter;
import io.roomscanner.customer.identity.application.LocalRegistrationServiceTest.MutableClock;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import io.roomscanner.customer.identity.domain.ShardId;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AvatarServiceTest {
  private static final String PREFIX = "https://portal.example/api/customers/avatars/";
  private static final byte[] KEY = new byte[32];

  private final AesGcmSecretSealer sealer = new AesGcmSecretSealer(KEY, new SecureRandom());
  private MutableClock clock;
  private H2Stores stores;
  private AvatarService avatars;
  private UUID customer;

  @BeforeEach
  void setUp() {
    clock = new MutableClock(Instant.parse("2026-12-30T04:00:00Z"));
    stores = new H2Stores();
    avatars = service(upload -> upload, "https://portal.example");
    customer = register("a@example.com", "312340001");
  }

  private AvatarService service(AvatarConverter converter, String origin) {
    return new AvatarService(
        stores.directory,
        stores.avatars::get,
        converter,
        sealer,
        clock,
        origin,
        Duration.ofMinutes(5));
  }

  @Test
  void aSavedPictureOpensThroughItsLinkOnly() throws Exception {
    assertThat(avatars.link(customer)).isEmpty();
    var saved = avatars.save(customer, upload(1, 2, 3));

    assertThat(saved.bytes()).isEqualTo(3);
    assertThat(saved.url()).startsWith(PREFIX).doesNotContain(customer.toString());
    assertThat(saved).hasToString("SavedAvatar[hidden]");
    assertThat(open(saved.url())).containsExactly(1, 2, 3);
    String link = avatars.link(customer).orElseThrow();
    assertThat(open(link)).containsExactly(1, 2, 3);
    // Another customer has no picture and no link to this one.
    assertThat(avatars.link(register("b@example.com", "312340002"))).isEmpty();
  }

  @Test
  void aNewPictureReplacesTheOldOne() throws Exception {
    String before = avatars.save(customer, upload(1)).url();
    avatars.save(customer, upload(2, 2));
    assertThat(open(before)).containsExactly(2, 2);
    assertThat(
            stores
                .shardSql(ShardId.A)
                .sql("SELECT COUNT(*) FROM avatar")
                .query(Integer.class)
                .single())
        .isOne();
  }

  @Test
  void anExpiredForgedOrForeignLinkOpensNothing() throws Exception {
    String token = token(avatars.save(customer, upload(1)).url());
    var encoder = java.util.Base64.getUrlEncoder().withoutPadding();
    String changed = (token.charAt(20) == 'A' ? "B" : "A");
    for (String other :
        List.of(
            "",
            "x",
            "%%%",
            "A".repeat(600),
            token.substring(0, 20) + changed + token.substring(21),
            token.substring(1),
            // Sealed here too, but for something else.
            encoder.encodeToString(sealer.seal("{\"sub\":\"" + customer + "\"}")),
            encoder.encodeToString(sealer.seal("reset " + customer + " 9999999999")),
            encoder.encodeToString(sealer.seal("avatar " + customer)),
            encoder.encodeToString(sealer.seal("avatar x 9999999999")))) {
      assertThat(avatars.open(other)).as(other).isEmpty();
    }
    assertThat(avatars.open(null)).isEmpty();

    clock.advance(Duration.ofMinutes(5).minusSeconds(1));
    assertThat(avatars.open(token)).isPresent();
    clock.advance(Duration.ofSeconds(1));
    assertThat(avatars.open(token)).isEmpty();
  }

  @Test
  void thePictureMovesWithTheAccount() throws Exception {
    String before = avatars.save(customer, upload(1, 2, 3)).url();
    var stored = stores.profiles.get(ShardId.A).find(customer).orElseThrow();
    var edited =
        new ProfilePorts.StoredProfile(
            customer,
            stored.email(),
            stored.authMethod(),
            stored.phone(),
            "KR",
            stored.birthday(),
            null,
            stored.version(),
            false);
    assertThat(stores.moves(clock).move(ShardId.A, ShardId.B, edited)).isTrue();

    assertThat(stores.directory.shardOf(customer)).contains(ShardId.B);
    assertThat(open(before)).containsExactly(1, 2, 3);
    assertThat(stores.avatars.get(ShardId.A).exists(customer)).isFalse();
    avatars.save(customer, upload(4));
    assertThat(stores.avatars.get(ShardId.B).find(customer)).hasValue(new byte[] {4});
  }

  @Test
  void aPictureIsNotChangedWhileTheAccountIsFrozen() throws Exception {
    String link = avatars.save(customer, upload(1)).url();
    var move = new Move(UUID.randomUUID(), customer, ShardId.A, ShardId.B);
    stores.moveJournal.start(move, Instant.EPOCH);
    int version = stores.profiles.get(ShardId.A).find(customer).orElseThrow().version();
    assertThat(stores.movable.get(ShardId.A).freeze(move, version)).isPresent();

    unavailable(() -> avatars.save(customer, upload(2)));
    assertThat(open(link)).containsExactly(1);
    assertThat(stores.moves(clock).settleUnfinished(50)).isOne();
    avatars.save(customer, upload(2));
    assertThat(open(link)).containsExactly(2);
  }

  @Test
  void anUploadThatIsTooLargeOrBrokenKeepsTheOldPicture() throws Exception {
    String link = avatars.save(customer, upload(1)).url();
    var seen = new AtomicInteger();
    avatars =
        service(
            upload -> {
              seen.incrementAndGet();
              throw new AvatarRefused(AvatarRefused.Kind.UNREADABLE, null);
            },
            "https://portal.example");
    refused(new byte[AvatarPorts.MAX_UPLOAD_BYTES + 1], AvatarRefused.Kind.TOO_LARGE);
    assertThat(seen).hasValue(0);
    refused(new byte[AvatarPorts.MAX_UPLOAD_BYTES], AvatarRefused.Kind.UNREADABLE);
    // Refused uploads give their turn back.
    for (int i = 0; i < 4; i++) {
      refused(new byte[1], AvatarRefused.Kind.UNREADABLE);
    }
    assertThat(open(link)).containsExactly(1);
  }

  @Test
  void onlyTwoUploadsAreHeldInMemoryAtOnce() throws Exception {
    var running = new AtomicInteger();
    var most = new AtomicInteger();
    var bothRunning = new CountDownLatch(2);
    avatars =
        service(
            upload -> {
              most.accumulateAndGet(running.incrementAndGet(), Math::max);
              bothRunning.countDown();
              try {
                bothRunning.await();
                Thread.sleep(20);
              } catch (InterruptedException ex) {
                throw new IllegalStateException(ex);
              }
              running.decrementAndGet();
              return upload;
            },
            "https://portal.example");
    try (var pool = Executors.newFixedThreadPool(6)) {
      var answers = new ArrayList<java.util.concurrent.Future<?>>();
      for (int i = 0; i < 6; i++) {
        answers.add(pool.submit(() -> avatars.save(customer, upload(1))));
      }
      for (var answer : answers) {
        answer.get();
      }
    }
    assertThat(most).hasValue(2);
  }

  @Test
  void anOutageAnUnknownAccountAndAMissingOriginAreToldApart() throws Exception {
    assertThatThrownBy(() -> avatars.save(UUID.randomUUID(), upload(1)))
        .isInstanceOfSatisfying(
            SessionFailure.class,
            ex -> assertThat(ex.kind()).isEqualTo(SessionFailure.Kind.UNAUTHENTICATED));

    String link = avatars.save(customer, upload(1)).url();
    var offline = service(upload -> upload, null);
    unavailable(() -> offline.save(customer, upload(1)));
    assertThat(offline.link(customer)).isEmpty();

    stores.shardSql(ShardId.A).sql("ALTER TABLE avatar RENAME TO avatar_away").update();
    unavailable(() -> avatars.save(customer, upload(1)));
    unavailable(() -> avatars.link(customer));
    unavailable(() -> avatars.open(token(link)));
  }

  private byte[] open(String link) {
    return avatars.open(token(link)).orElseThrow();
  }

  private static String token(String link) {
    return link.substring(PREFIX.length());
  }

  private static InputStream upload(int... values) {
    byte[] bytes = new byte[values.length];
    for (int i = 0; i < values.length; i++) {
      bytes[i] = (byte) values[i];
    }
    return new ByteArrayInputStream(bytes);
  }

  private void refused(byte[] upload, AvatarRefused.Kind kind) {
    assertThatThrownBy(() -> avatars.save(customer, new ByteArrayInputStream(upload)))
        .isInstanceOfSatisfying(AvatarRefused.class, ex -> assertThat(ex.kind()).isEqualTo(kind));
  }

  private static void unavailable(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            ProfileFailure.class,
            ex -> assertThat(ex.kind()).isEqualTo(ProfileFailure.Kind.UNAVAILABLE));
  }

  private UUID register(String email, String phone) {
    return new LocalRegistrationService(
            stores.directory,
            stores.shards::get,
            raw -> "h:" + raw,
            sealer,
            (purpose, recipient, token) -> true,
            new ActivationTokens(new SecureRandom()),
            UUID::randomUUID,
            Clock.systemUTC(),
            new LocalRegistrationService.Settings(Duration.ofHours(24), Duration.ofMinutes(10)))
        .register(
            new RegistrationForm(
                email, "+81", phone, "JP", "1990-01-01", null, "Synthetic1!", "Synthetic1!"))
        .customerId();
  }
}
