package io.roomscanner.customer.discovery.fixtures;

import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Public fields only. Sample coordinates stay in the browser's test dataset. */
record FixtureBranch(UUID id, String address) {
  private record Key(String market, String provider, RoomType type) {}

  private static final Map<Key, FixtureBranch> branches = load();

  private static Map<Key, FixtureBranch> load() {
    var entries = new HashMap<Key, FixtureBranch>();
    var ids = new HashSet<UUID>();
    var stream = Objects.requireNonNull(FixtureBranch.class.getResourceAsStream("/branches.tsv"));
    try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
      for (String line; (line = reader.readLine()) != null; ) {
        String[] fields = line.split("\t");
        var branch =
            new FixtureBranch(UUID.fromString(fields[3]), fields[4].equals("-") ? null : fields[4]);
        if (!ids.add(branch.id())) throw new IllegalStateException("Duplicate fixture branch");
        for (String type : fields[2].split(",")) {
          var key = new Key(fields[0], fields[1], RoomType.valueOf(type));
          if (entries.put(key, branch) != null)
            throw new IllegalStateException("Ambiguous room location " + key);
        }
      }
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
    return Map.copyOf(entries);
  }

  static FixtureBranch forRoom(String market, String provider, RoomType type) {
    var key = new Key(market, provider, type);
    var branch = branches.get(key);
    if (branch != null) return branch;
    var source = FixtureMarkets.get(market);
    if (source == null || source.basePrice() != 0)
      throw new IllegalStateException("Missing fixture branch " + key);
    var id = UUID.nameUUIDFromBytes(key.toString().getBytes(StandardCharsets.UTF_8));
    return new FixtureBranch(id, null);
  }
}
