package io.roomscanner.customer.identity.adapters.in.http;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;

import com.networknt.schema.Error;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import io.roomscanner.customer.identity.adapters.out.crypto.AesGcmSecretSealer;
import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcRefreshSessions;
import io.roomscanner.customer.identity.adapters.out.token.JweAccessTokens;
import io.roomscanner.customer.identity.application.AccountMovePorts.Move;
import io.roomscanner.customer.identity.application.ActivationTokens;
import io.roomscanner.customer.identity.application.CustomerProfileService;
import io.roomscanner.customer.identity.application.LocalRegistrationService;
import io.roomscanner.customer.identity.application.SessionPorts.RevokedIds;
import io.roomscanner.customer.identity.application.SessionService;
import io.roomscanner.customer.identity.application.SignInPorts.SessionIdentity;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import io.roomscanner.customer.identity.domain.ShardId;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What a signed-in customer really gets from both profile operations, checked against the merged
 * contract (#102). The session, the service and JDBC on H2 are the real ones. Only the revocation
 * store is a fake.
 *
 * <p>customer-profile-contract.json holds the two operations and everything they refer to, copied
 * from customer-portal.openapi.yaml at api-contract d318dcf. Synthetic data.
 */
class ProfileContractTest {
  private static final String FIXTURE_SHA256 =
      "8a1be902dda21a7e7125d810475fdad0ae03b9c73d3d5e391019ba5aacbee834";
  // Only a name for the schemas. Nothing is loaded from it.
  private static final String CONTRACT = "https://contract.example/customer-profile.json";
  private static final String PASSWORD = "Synthetic1!";

  private final JsonMapper json = new JsonMapper();
  private final Set<UUID> revoked = new HashSet<>();
  private boolean revocationsDown;
  private JsonNode contract;
  private SchemaRegistry schemas;
  private H2Stores stores;
  private LocalRegistrationService registration;
  private final List<String> activationTokens = new ArrayList<>();
  private SessionService sessions;
  private MockMvc mvc;
  private UUID customer;
  private String token;

  @BeforeEach
  void setUp() throws Exception {
    String fixture;
    try (var input = getClass().getResourceAsStream("/customer-profile-contract.json")) {
      fixture = new String(input.readAllBytes(), UTF_8).replace("\r\n", "\n");
    }
    assertThat(
            HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(fixture.getBytes(UTF_8))))
        .isEqualTo(FIXTURE_SHA256);
    contract = json.readTree(fixture);
    schemas =
        SchemaRegistry.withDefaultDialect(
            SpecificationVersion.DRAFT_2020_12,
            builder ->
                builder
                    .schemas(Map.of(CONTRACT, fixture))
                    .schemaRegistryConfig(
                        SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));

    stores = new H2Stores();
    var random = new SecureRandom();
    var sealer = new AesGcmSecretSealer(new byte[32], random);
    registration =
        new LocalRegistrationService(
            stores.directory,
            stores.shards::get,
            raw -> "h:" + raw,
            sealer,
            (purpose, recipient, mailed) -> activationTokens.add(mailed),
            new ActivationTokens(random),
            UUID::randomUUID,
            Clock.systemUTC(),
            new LocalRegistrationService.Settings(Duration.ofHours(24), Duration.ofMinutes(10)));
    var revocations =
        new RevokedIds() {
          @Override
          public boolean anyRevoked(List<UUID> ids) {
            if (revocationsDown) {
              throw new IllegalStateException("synthetic outage");
            }
            return ids.stream().anyMatch(revoked::contains);
          }

          @Override
          public void revoke(List<UUID> ids, Duration lifetime) {
            revoked.addAll(ids);
          }
        };
    sessions =
        new SessionService(
            stores.directory,
            shard -> {
              var source = stores.shardSources.get(shard);
              return new JdbcRefreshSessions(
                  JdbcClient.create(source),
                  new TransactionTemplate(new DataSourceTransactionManager(source)));
            },
            revocations,
            new JweAccessTokens(new byte[32], Duration.ofMinutes(15), random),
            random,
            UUID::randomUUID,
            Clock.systemUTC(),
            new SessionService.Settings(
                Duration.ofMinutes(15), Duration.ofDays(7), Duration.ofSeconds(10)));
    var profiles =
        new CustomerProfileService(
            stores.directory,
            stores.phoneClaims,
            stores.profiles::get,
            stores.moves(Clock.systemUTC()),
            sealer,
            UUID::randomUUID,
            Clock.systemUTC(),
            Duration.ofMinutes(2));
    mvc = MockMvcBuilders.standaloneSetup(new ProfileController(sessions, profiles)).build();

    customer = register("a@example.com", "312340001");
    token =
        sessions
            .open(
                ShardId.A,
                new SessionIdentity(customer, "CUSTOMER", "a@example.com"),
                "h:" + PASSWORD,
                Clock.systemUTC().instant())
            .accessToken()
            .value();
  }

  @Test
  void readingAndSavingAnswerAsTheContractSays() throws Exception {
    var profile = read(200);
    assertThat(profile.get("customerId").stringValue()).isEqualTo(customer.toString());
    assertThat(profile.get("passportNumber").isNull()).isTrue();
    assertThat(profile.get("authMethod").stringValue()).isEqualTo("LOCAL");

    var saved =
        edit(
            200,
            """
            {"phone":{"dialCode":"+81","number":"312340002"},"countryOfResidence":"JP",
             "birthday":"1991-02-03","passportNumber":"P1234567"}
            """);
    assertThat(saved.get("passportNumber").stringValue()).isEqualTo("P1234567");
    assertThat(read(200)).isEqualTo(saved);
    assertThat(edit(200, "{\"passportNumber\":null}").get("passportNumber").isNull()).isTrue();
  }

  /** The same access token goes on, because it does not name a shard. */
  @Test
  void aCountryOnTheOtherShardAnswersAsTheContractSays() throws Exception {
    var saved =
        edit(
            200,
            """
            {"phone":{"dialCode":"+82","number":"1012340002"},"countryOfResidence":"KR"}
            """);

    assertThat(saved.get("countryOfResidence").stringValue()).isEqualTo("KR");
    assertThat(stores.directory.shardOf(customer)).contains(ShardId.B);
    assertThat(read(200)).isEqualTo(saved);
    assertThat(edit(200, "{\"birthday\":\"1991-02-03\"}").get("birthday").stringValue())
        .isEqualTo("1991-02-03");
  }

  /** A move that stopped halfway asks to try again until recovery has ended it. */
  @Test
  void aStoppedMoveAnswersAsTheContractSays() throws Exception {
    var before = read(200);
    var move = new Move(UUID.randomUUID(), customer, ShardId.A, ShardId.B);
    stores.moveJournal.start(move, Instant.EPOCH);
    int version = stores.profiles.get(ShardId.A).find(customer).orElseThrow().version();
    assertThat(stores.movable.get(ShardId.A).freeze(move, version)).isPresent();

    assertThat(edit(503, "{\"countryOfResidence\":\"KR\"}").get("code").stringValue())
        .isEqualTo("SERVICE_UNAVAILABLE");
    assertThat(read(200)).isEqualTo(before);

    assertThat(stores.moves(Clock.systemUTC()).settleUnfinished(50)).isOne();
    edit(200, "{\"countryOfResidence\":\"KR\"}");
  }

  @Test
  void aGoogleAccountAnswersAsTheContractSays() throws Exception {
    stores
        .shardSql(ShardId.A)
        .sql("UPDATE customer_account SET auth_method = 'GOOGLE', password_hash = NULL")
        .update();

    assertThat(read(200).get("authMethod").stringValue()).isEqualTo("GOOGLE");
    assertThat(edit(200, "{\"birthday\":\"1991-02-03\"}").get("authMethod").stringValue())
        .isEqualTo("GOOGLE");
  }

  @Test
  void everyFailureAnswersAsTheContractSays() throws Exception {
    register("b@example.com", "312340009");
    assertThat(edit(400, "{\"birthday\":\"2026-02-30\"}").at("/details/0/field").stringValue())
        .isEqualTo("birthday");
    assertThat(edit(400, "{\"birthday\":").get("code").stringValue())
        .isEqualTo("VALIDATION_FAILED");
    assertThat(
            edit(409, "{\"phone\":{\"dialCode\":\"+81\",\"number\":\"312340009\"}}")
                .get("code")
                .stringValue())
        .isEqualTo("PHONE_TAKEN");

    revocationsDown = true;
    assertThat(read(503).get("code").stringValue()).isEqualTo("SERVICE_UNAVAILABLE");
    edit(503, "{\"birthday\":\"1991-02-03\"}");
    revocationsDown = false;

    sessions.signOut(token);
    assertThat(read(401).get("code").stringValue()).isEqualTo("UNAUTHENTICATED");
    edit(401, "{\"birthday\":\"1991-02-03\"}");
  }

  /** A check that accepts everything would look the same as a correct answer. */
  @Test
  void theCheckNoticesABrokenAnswer() throws Exception {
    var profile = (ObjectNode) read(200);
    for (String required :
        List.of("customerId", "email", "phone", "countryOfResidence", "birthday", "authMethod")) {
      var broken = profile.deepCopy();
      broken.remove(required);
      assertThat(problems("get", 200, broken)).as(required).isNotEmpty();
    }
    for (String field :
        List.of(
            "\"authMethod\":\"SSO\"",
            "\"birthday\":\"03/02/1991\"",
            "\"customerId\":\"1\"",
            "\"countryOfResidence\":\"JPN\"",
            "\"passportNumber\":7",
            "\"phone\":{\"dialCode\":\"+81\",\"number\":312340001}",
            // Commerce owns the membership, so the contract no longer has it here.
            "\"membership\":{\"tier\":\"STANDARD\"}")) {
      var broken = profile.deepCopy();
      broken.setAll((ObjectNode) json.readTree("{" + field + "}"));
      assertThat(problems("get", 200, broken)).as(field).isNotEmpty();
    }
    assertThat(problems("get", 401, json.readTree("{\"code\":\"UNAUTHENTICATED\"}"))).isNotEmpty();
  }

  private JsonNode read(int status) throws Exception {
    return answer("get", status, get("/customers/me"));
  }

  private JsonNode edit(int status, String body) throws Exception {
    if (status == 200) {
      assertThat(
              problems(
                  contract.at(
                      "/paths/~1customers~1me/patch/requestBody/content"
                          + "/application~1merge-patch+json/schema/$ref"),
                  json.readTree(body)))
          .as("the edit itself")
          .isEmpty();
    }
    return answer(
        "patch",
        status,
        patch("/customers/me").contentType("application/merge-patch+json").content(body));
  }

  private JsonNode answer(String operation, int status, MockHttpServletRequestBuilder request)
      throws Exception {
    var response =
        mvc.perform(request.header("Authorization", "Bearer " + token)).andReturn().getResponse();
    assertThat(response.getStatus()).isEqualTo(status);
    assertThat(response.getContentType()).isEqualTo("application/json");
    var body = json.readTree(response.getContentAsString(UTF_8));
    assertThat(problems(operation, status, body)).isEmpty();
    return body;
  }

  private List<Error> problems(String operation, int status, JsonNode body) {
    var response = contract.at("/paths/~1customers~1me/" + operation + "/responses/" + status);
    if (response.has("$ref")) {
      response = contract.at(response.get("$ref").stringValue().substring(1));
    }
    return problems(response.at("/content/application~1json/schema/$ref"), body);
  }

  /** A field that the contract does not name is a problem too. */
  private List<Error> problems(JsonNode reference, JsonNode body) {
    var schema = json.createObjectNode();
    schema.put("$ref", CONTRACT + reference.stringValue());
    schema.put("unevaluatedProperties", false);
    return schemas.getSchema(schema).validate(body);
  }

  private UUID register(String email, String phone) {
    UUID id =
        registration
            .register(
                new RegistrationForm(
                    email, "+81", phone, "JP", "1990-01-01", null, PASSWORD, PASSWORD))
            .customerId();
    registration.activate(activationTokens.getLast());
    return id;
  }
}
