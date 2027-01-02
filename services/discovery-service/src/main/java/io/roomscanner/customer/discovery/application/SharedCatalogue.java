package io.roomscanner.customer.discovery.application;

import io.roomscanner.customer.discovery.application.RoomLookup.*;
import io.roomscanner.customer.discovery.application.SearchProviders.*;
import java.util.*;
import java.util.concurrent.TimeoutException;

/** Only installed by an explicitly configured PMS adapter. Never falls back to local inventory. */
public final class SharedCatalogue implements SearchProviders.Catalogue, RoomLookup.Catalogue {
  public static final String REQUESTER = "SQUAD-10";
  private static final int MAX_PAGES = 10;
  private static final int ROOM_LIMIT = 50;
  private final Gateway gateway;

  public SharedCatalogue(Gateway gateway) {
    this.gateway = Objects.requireNonNull(gateway);
  }

  public enum Mode {
    ALL,
    ANY
  }

  public record Market(String cityCode, String city, String owner) {}

  public record Owned<T>(String owner, T value) {
    public Owned {
      if (value == null) throw new InvalidReply();
    }
  }

  public record Batch<T>(List<Owned<T>> items, String nextCursor) {
    public Batch {
      items = List.copyOf(items);
    }
  }

  public record Branch(UUID id, String cityCode) {}

  public record Provider(
      String owner,
      UUID id,
      String cityCode,
      String name,
      Category category,
      List<Branch> branches,
      ProviderRating rating) {
    public Provider(
        String owner,
        UUID id,
        String cityCode,
        String name,
        Category category,
        List<Branch> branches) {
      this(owner, id, cityCode, name, category, branches, null);
    }
  }

  public record Rooms(
      String requester, String cityCode, UUID providerId, UUID roomId, int limit, String cursor) {}

  /**
   * Authenticated, correlated PMS-API-01..05 projections. The transport must verify the envelope
   * and branch market, map listed counts and exact USD, and reject missing cursor metadata. The
   * provider projection retains each PMS-API-03 branch's original ID and city. Only a definitive
   * not-found maps to Optional.empty().
   */
  public interface Gateway {
    List<Market> cities(String requester) throws TimeoutException;

    Batch<Match> search(String requester, Mode mode, Query catalogueQuery) throws TimeoutException;

    Optional<Provider> provider(String requester, String cityCode, UUID id) throws TimeoutException;

    Optional<Batch<Room>> rooms(Rooms request) throws TimeoutException;
  }

  public static String owner(String code) {
    if (code == null || !code.matches("[A-Z]{2}-[A-Z]{3}")) return null;
    return switch (code.substring(0, 2)) {
      case "VN", "TH" -> "SQUAD-9";
      case "FR", "DE" -> "SQUAD-4";
      default -> null;
    };
  }

  private List<Market> markets() throws TimeoutException {
    var markets = gateway.cities(REQUESTER);
    if (markets == null || markets.stream().anyMatch(m -> m == null || m.cityCode() == null))
      throw new InvalidReply();
    return markets;
  }

  private Optional<Market> resolve(String code) throws TimeoutException {
    var matches = markets().stream().filter(m -> m.cityCode().equals(code)).toList();
    String expected = owner(code);
    if (matches.isEmpty()) {
      if (expected == null) throw new InvalidSelection(InvalidSelection.Reason.LOCATION);
      return Optional.empty();
    }
    if (expected == null || matches.size() != 1 || !expected.equals(matches.getFirst().owner()))
      throw new InvalidReply();
    var market = matches.getFirst();
    if (market.city() == null || market.city().isBlank()) throw new InvalidReply();
    return Optional.of(market);
  }

  private Market resolveSearch(Query query) throws TimeoutException {
    if (query.cityCode() != null)
      return resolve(query.cityCode())
          .orElseThrow(() -> new InvalidSelection(InvalidSelection.Reason.LOCATION));
    var matches =
        markets().stream()
            .filter(market -> market.cityCode().startsWith(query.country() + "-"))
            .filter(market -> query.city().equalsIgnoreCase(market.city()))
            .toList();
    if (matches.size() != 1) throw new InvalidSelection(InvalidSelection.Reason.LOCATION);
    var market = matches.getFirst();
    String expected = owner(market.cityCode());
    if (expected == null || !expected.equals(market.owner())) throw new InvalidReply();
    return market;
  }

  @Override
  public Page findExact(Query q) throws TimeoutException {
    return search(q, Mode.ALL);
  }

  public Page search(Query query, Mode mode) throws TimeoutException {
    var market = resolveSearch(query);
    var q = query.cityCode() == null ? query.withMarket(market.city(), market.cityCode()) : query;
    if (!q.city().equals(market.city()) || !q.cityCode().startsWith(q.country() + "-"))
      throw new InvalidSelection(InvalidSelection.Reason.LOCATION);
    var seen = new HashSet<String>();
    String cursor = q.cursor();
    for (int i = 0; i < MAX_PAGES; i++) {
      seen.add(cursor);
      var request =
          new Query(
              q.city(),
              q.country(),
              q.cityCode(),
              q.providerName(),
              q.categories(),
              q.roomTypes(),
              q.amenities(),
              q.limit(),
              new Stay(null, null, null, null, null),
              cursor);
      Batch<Match> batch;
      try {
        batch = gateway.search(REQUESTER, mode, request);
      } catch (InvalidSelection invalid) {
        // Only the original caller cursor identifies a browser paging error.
        // A refused cursor obtained while skipping withdrawn pages is upstream.
        if (invalid.reason() == InvalidSelection.Reason.CURSOR && (i != 0 || q.cursor() == null))
          throw new InvalidReply();
        throw invalid;
      }
      cursor = advance(seen, batch, q.limit());
      // Defensive only: skip an empty advancing page, but never publish a partial
      // ANY snapshot as if it were a full page. PMS owns snapshot order and refill.
      if (batch.items().isEmpty() && cursor != null) continue;
      if (mode == Mode.ANY && cursor != null && batch.items().size() < q.limit())
        throw new InvalidReply();
      var ids = new HashSet<String>();
      var result = new ArrayList<Match>();
      for (var item : batch.items()) {
        var m = item.value();
        if (!market.owner().equals(item.owner())
            || !q.cityCode().equals(m.cityCode())
            || !q.city().equals(m.city())
            || !q.country().equals(m.country())
            || m.stockBasis() != StockBasis.CATALOGUE
            || m.name() == null
            || m.name().isBlank()
            || m.category() == null
            || m.roomTypes() == null
            || m.roomTypes().isEmpty()
            || m.quantity() < 0
            || m.fromPrice() == null
            || m.fromPrice().signum() < 0
            || m.fromPrice().stripTrailingZeros().scale() > 2
            || m.id() == null
            || !m.id().matches("(?i)[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
            || !ids.add(m.id().toLowerCase(Locale.ROOT))) throw new InvalidReply();
        result.add(m);
      }
      return new Page(result, cursor);
    }
    throw new InvalidReply();
  }

  private static String advance(Set<String> seen, Batch<?> batch, int limit) {
    if (batch == null) throw new InvalidReply();
    var next = batch.nextCursor();
    if (batch.items().size() > limit
        || (next != null && (next.isBlank() || next.length() > 1024 || seen.contains(next))))
      throw new InvalidReply();
    return next;
  }

  private Optional<Listing> read(Selection q, UUID id) throws TimeoutException {
    var resolved = resolve(q.cityCode());
    // The last shared room can disappear after a customer saves a provider or room link.
    if (resolved.isEmpty()) return Optional.empty();
    var market = resolved.get();
    var provider = gateway.provider(REQUESTER, q.cityCode(), q.providerId());
    if (provider == null) throw new InvalidReply();
    if (provider.isEmpty()) return Optional.empty();
    var p = provider.get();
    if (!market.owner().equals(p.owner())
        || p.name() == null
        || p.name().isBlank()
        || p.category() == null
        || !q.providerId().equals(p.id())
        || !q.cityCode().equals(p.cityCode())
        || p.branches() == null
        || p.branches().isEmpty()) throw new InvalidReply();
    var branchIds = new HashSet<UUID>();
    for (var branch : p.branches()) {
      if (branch == null
          || branch.id() == null
          || !market.cityCode().equals(branch.cityCode())
          || !branchIds.add(branch.id())) throw new InvalidReply();
    }
    var rooms = new ArrayList<Room>();
    var seen = new HashSet<String>();
    var ids = new HashSet<UUID>();
    var addresses = new HashMap<UUID, Optional<String>>();
    String cursor = null;
    for (int i = 0; i < MAX_PAGES; i++) {
      seen.add(cursor);
      int limit = id == null ? ROOM_LIMIT : 1;
      var response = gateway.rooms(new Rooms(REQUESTER, q.cityCode(), p.id(), id, limit, cursor));
      if (response == null) throw new InvalidReply();
      if (response.isEmpty()) {
        if (i == 0) return Optional.empty();
        throw new InvalidReply();
      }
      var batch = response.get();
      cursor = advance(seen, batch, limit);
      if (id != null && (cursor != null || batch.items().size() != 1)) throw new InvalidReply();
      for (var item : batch.items()) {
        var r = item.value();
        if (!market.owner().equals(item.owner())
            || !branchIds.contains(r.branchId())
            || (r.branchAddress() != null && r.branchAddress().isBlank())
            || r.images().isEmpty()
            || r.images().size() > 10
            || r.images().stream()
                .anyMatch(
                    uri ->
                        !"https".equalsIgnoreCase(uri.getScheme())
                            || uri.getHost() == null
                            || uri.getUserInfo() != null)
            || r.roomId() == null
            || r.basis() != Basis.CATALOGUE
            || r.discount() != null
            || !ids.add(r.roomId())
            || (id != null && !id.equals(r.roomId()))) throw new InvalidReply();
        var address = Optional.ofNullable(r.branchAddress());
        if (!addresses.computeIfAbsent(r.branchId(), ignored -> address).equals(address))
          throw new InvalidReply();
        rooms.add(r);
      }
      if (cursor == null)
        return Optional.of(
            new Listing(q.cityCode(), p.id(), p.name(), p.category(), rooms, p.rating()));
    }
    throw new InvalidReply();
  }

  @Override
  public Optional<Listing> list(Selection q) throws TimeoutException {
    return read(q, null);
  }

  @Override
  public Optional<Detail> detail(Selection q, UUID id) throws TimeoutException {
    return read(q, id).map(l -> new Detail(l.cityCode(), l.providerId(), l.rooms().getFirst()));
  }
}
