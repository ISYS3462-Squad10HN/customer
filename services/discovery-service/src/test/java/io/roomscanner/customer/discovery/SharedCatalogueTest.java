package io.roomscanner.customer.discovery;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.discovery.application.RoomLookup;
import io.roomscanner.customer.discovery.application.RoomLookup.*;
import io.roomscanner.customer.discovery.application.SearchProviders.*;
import io.roomscanner.customer.discovery.application.SharedCatalogue;
import io.roomscanner.customer.discovery.application.SharedCatalogue.*;
import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.TimeoutException;
import java.util.stream.IntStream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SharedCatalogueTest {
  private final Gateway api = mock(Gateway.class);
  private final SharedCatalogue shared = new SharedCatalogue(api);
  private final UUID provider = UUID.randomUUID();
  private final UUID branch = UUID.randomUUID();
  private final Market market = new Market("VN-DAD", "Da Nang", "SQUAD-9");
  private final Selection selection = new Selection("VN-DAD", provider, null, null, 1);
  private final Query query =
      new Query(
          "Da Nang",
          "VN",
          "VN-DAD",
          "Hotel",
          Set.of(),
          Set.of(),
          Set.of(),
          1,
          new Stay(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 2), 1, 2, 0),
          null);
  private final Match match =
      new Match(
          provider.toString(),
          "Hotel",
          Category.HOTEL,
          "Da Nang",
          "VN",
          "VN-DAD",
          Set.of(RoomType.DOUBLE_BED),
          Set.of(),
          StockBasis.CATALOGUE,
          3,
          new BigDecimal("55.10"));

  @BeforeEach
  void registry() throws Exception {
    when(api.cities("SQUAD-10")).thenReturn(List.of(market));
    when(api.provider("SQUAD-10", "VN-DAD", provider))
        .thenReturn(
            Optional.of(
                new Provider(
                    "SQUAD-9",
                    provider,
                    "VN-DAD",
                    "Hotel",
                    Category.HOTEL,
                    List.of(new Branch(branch, "VN-DAD")))));
  }

  private Owned<Room> room(int i) {
    return room(i, branch);
  }

  private Owned<Room> room(int i, UUID branchId) {
    return new Owned<>(
        "SQUAD-9",
        new Room(
            new UUID(0, i),
            branchId,
            "123 Lakeview Road",
            "Double",
            RoomType.DOUBLE_BED,
            Basis.CATALOGUE,
            2,
            new BigDecimal("55.10"),
            Set.of(),
            List.of(URI.create("https://example.org/image")),
            null));
  }

  @Test
  void coldLinkChecksMarketOwnerProviderAndRoom() throws Exception {
    UUID id = new UUID(0, 1);
    var request = new Rooms("SQUAD-10", "VN-DAD", provider, id, 1, null);
    when(api.rooms(request))
        .thenReturn(Optional.of(new Batch<>(List.of(room(1)), null)))
        .thenReturn(Optional.empty())
        .thenReturn(Optional.of(new Batch<>(List.of(room(2)), null)));
    var lookup = new RoomLookup(shared);
    assertThat(lookup.detail(selection, id)).contains(room(1).value());
    assertThat(lookup.detail(selection, id)).isEmpty();
    assertThatThrownBy(() -> lookup.detail(selection, id)).isInstanceOf(InvalidReply.class);
    verify(api, times(3)).cities("SQUAD-10");
  }

  @ParameterizedTest
  @ValueSource(ints = {21, 51})
  void aggregatesBeforeReturning(int count) throws Exception {
    when(api.rooms(any()))
        .thenAnswer(
            inv -> {
              Rooms request = inv.getArgument(0);
              int start = request.cursor() == null ? 0 : 20;
              int end = start == 0 ? 20 : count;
              return Optional.of(
                  new Batch<>(
                      IntStream.range(start, end).mapToObj(this::room).toList(),
                      end == count ? null : "next"));
            });
    assertThat(new RoomLookup(shared).list(selection).orElseThrow().rooms()).hasSize(count);
  }

  @Test
  void neverExposesPartialOrDuplicateRooms() throws Exception {
    var first = new Rooms("SQUAD-10", "VN-DAD", provider, null, 50, null);
    var next = new Rooms("SQUAD-10", "VN-DAD", provider, null, 50, "next");
    when(api.rooms(first)).thenReturn(Optional.of(new Batch<>(List.of(room(1)), "next")));
    when(api.rooms(next))
        .thenReturn(Optional.of(new Batch<>(List.of(room(1)), null)))
        .thenReturn(Optional.empty())
        .thenThrow(new TimeoutException());
    for (int i = 0; i < 2; i++)
      assertThatThrownBy(() -> shared.list(selection)).isInstanceOf(InvalidReply.class);
    assertThatThrownBy(() -> shared.list(selection)).isInstanceOf(TimeoutException.class);
  }

  @Test
  void rejectsAnUnlistedBranchOnALaterPage() throws Exception {
    var first = new Rooms("SQUAD-10", "VN-DAD", provider, null, 50, null);
    var next = new Rooms("SQUAD-10", "VN-DAD", provider, null, 50, "next");
    when(api.rooms(first)).thenReturn(Optional.of(new Batch<>(List.of(room(1)), "next")));
    when(api.rooms(next))
        .thenReturn(Optional.of(new Batch<>(List.of(room(2, UUID.randomUUID())), null)));
    assertThatThrownBy(() -> shared.list(selection)).isInstanceOf(InvalidReply.class);
  }

  @Test
  void malformedProviderBranchesFailBeforeReadingRooms() throws Exception {
    for (List<Branch> branches :
        List.of(
            List.<Branch>of(),
            List.of(new Branch(branch, "VN-HAN")),
            List.of(new Branch(branch, "VN-DAD"), new Branch(branch, "VN-DAD")),
            List.of(new Branch(null, "VN-DAD")))) {
      when(api.provider("SQUAD-10", "VN-DAD", provider))
          .thenReturn(
              Optional.of(
                  new Provider("SQUAD-9", provider, "VN-DAD", "Hotel", Category.HOTEL, branches)));
      assertThatThrownBy(() -> shared.list(selection)).isInstanceOf(InvalidReply.class);
    }
    verify(api, never()).rooms(any());
  }

  @Test
  void malformedGatewayResponsesDoNotMasqueradeAsMissingRooms() throws Exception {
    when(api.cities("SQUAD-10"))
        .thenReturn(null)
        .thenReturn(List.of(new Market("VN-DAD", " ", "SQUAD-9")))
        .thenReturn(List.of(market));
    assertThatThrownBy(() -> shared.list(selection)).isInstanceOf(InvalidReply.class);
    assertThatThrownBy(() -> shared.list(selection)).isInstanceOf(InvalidReply.class);
    when(api.provider("SQUAD-10", "VN-DAD", provider)).thenReturn(null);
    assertThatThrownBy(() -> shared.list(selection)).isInstanceOf(InvalidReply.class);
    verify(api, never()).rooms(any());
  }

  @Test
  void missingEnvelopesAreNotEmptyResults() throws Exception {
    when(api.search(any(), any(), any())).thenReturn(null);
    assertThatThrownBy(() -> shared.findExact(query)).isInstanceOf(InvalidReply.class);
    when(api.rooms(any())).thenReturn(null);
    assertThatThrownBy(() -> shared.list(selection)).isInstanceOf(InvalidReply.class);
  }

  @Test
  void validatesConfiguredCountriesAndRegistry() throws Exception {
    assertThat(SharedCatalogue.owner("FR-PAR")).isEqualTo("SQUAD-4");
    assertThat(SharedCatalogue.owner("DE-BER")).isEqualTo("SQUAD-4");
    assertThat(SharedCatalogue.owner("TH-BKK")).isEqualTo("SQUAD-9");
    assertThat(SharedCatalogue.owner("JP-TYO")).isNull();
    assertThat(SharedCatalogue.owner("VN")).isNull();
    when(api.cities("SQUAD-10"))
        .thenReturn(List.of(market, market))
        .thenReturn(List.of(new Market("VN-DAD", "Da Nang", "SQUAD-4")))
        .thenReturn(List.of());
    for (int i = 0; i < 2; i++)
      assertThatThrownBy(() -> shared.list(selection)).isInstanceOf(InvalidReply.class);
    assertThat(shared.list(selection)).isEmpty();
    verify(api, never()).rooms(any());
  }

  @Test
  void skipsWithdrawnPagesWithoutSendingStayAndPropagatesExpiry() throws Exception {
    when(api.search(eq("SQUAD-10"), eq(Mode.ANY), any()))
        .thenAnswer(
            inv -> {
              Query q = inv.getArgument(2);
              assertThat(q.stay()).isEqualTo(new Stay(null, null, null, null, null));
              return q.cursor() == null
                  ? new Batch<Match>(List.of(), "next")
                  : new Batch<>(List.of(new Owned<>("SQUAD-9", match)), null);
            });
    assertThat(shared.search(query, Mode.ANY).matches()).containsExactly(match);
    when(api.search(eq("SQUAD-10"), eq(Mode.ALL), any()))
        .thenThrow(new InvalidSelection(InvalidSelection.Reason.CURSOR));
    var next =
        new Query(
            query.city(),
            query.country(),
            query.cityCode(),
            query.providerName(),
            query.categories(),
            query.roomTypes(),
            query.amenities(),
            query.limit(),
            query.stay(),
            "browser-cursor");
    assertThatThrownBy(() -> shared.findExact(next)).isInstanceOf(InvalidSelection.class);
    assertThatThrownBy(() -> shared.findExact(query)).isInstanceOf(InvalidReply.class);
    doReturn(new Batch<Match>(List.of(), "internal-cursor"))
        .doThrow(new InvalidSelection(InvalidSelection.Reason.CURSOR))
        .when(api)
        .search(eq("SQUAD-10"), eq(Mode.ANY), any());
    assertThatThrownBy(() -> shared.search(next, Mode.ANY)).isInstanceOf(InvalidReply.class);
  }

  @Test
  void anyMayEndShortOnlyAtSnapshotExhaustion() throws Exception {
    var two =
        new Query(
            query.city(),
            query.country(),
            query.cityCode(),
            query.providerName(),
            query.categories(),
            query.roomTypes(),
            query.amenities(),
            2,
            query.stay(),
            null);
    var single = List.of(new Owned<>("SQUAD-9", match));
    when(api.search(eq("SQUAD-10"), eq(Mode.ANY), any()))
        .thenReturn(new Batch<>(single, "next"))
        .thenReturn(new Batch<>(single, null));
    assertThatThrownBy(() -> shared.search(two, Mode.ANY)).isInstanceOf(InvalidReply.class);
    var end = shared.search(two, Mode.ANY);
    assertThat(end.matches()).containsExactly(match);
    assertThat(end.nextCursor()).isNull();
    verify(api, never()).search(any(), eq(Mode.ALL), any());
  }

  @Test
  void rejectsWrongSourceAndBoundsCursorWork() throws Exception {
    when(api.search(any(), any(), any()))
        .thenReturn(new Batch<>(List.of(new Owned<>("SQUAD-4", match)), null))
        .thenReturn(new Batch<>(List.of(), "same"))
        .thenReturn(new Batch<>(List.of(), "same"))
        .thenAnswer(inv -> new Batch<Match>(List.of(), UUID.randomUUID().toString()));
    for (int i = 0; i < 3; i++)
      assertThatThrownBy(() -> shared.findExact(query)).isInstanceOf(InvalidReply.class);
    verify(api, times(13)).search(any(), any(), any());
  }
}
