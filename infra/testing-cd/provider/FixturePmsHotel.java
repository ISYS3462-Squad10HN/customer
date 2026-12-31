package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/** Synthetic hotels that Squad 9 shares through the PMS. */
record FixturePmsHotel(City city, String name, Category category, List<Room> rooms) {
  /** Listed by country, then name, as the contract asks. */
  enum City {
    BANGKOK("TH-BKK", "Bangkok", "Asia/Bangkok"),
    DA_NANG("VN-DAD", "Da Nang", "Asia/Ho_Chi_Minh"),
    HANOI("VN-HAN", "Hanoi", "Asia/Ho_Chi_Minh");

    final String code;
    final String label;
    final String timeZone;

    City(String code, String label, String timeZone) {
      this.code = code;
      this.label = label;
      this.timeZone = timeZone;
    }
  }

  enum Amenity {
    FREE_WIFI,
    PRIVATE_BATHROOM,
    AIR_CONDITIONING,
    DISABLED_FACILITIES,
    KITCHEN,
    WASHING_MACHINE,
    PETS_ALLOWED
  }

  record Room(String name, RoomType type, Set<Amenity> amenities, int quantity, int price) {}

  /** Found by a search, then no longer shared. */
  static final String WITHDRAWN = "Hanoi Withdrawn Inn";

  /** Its last room is listed, then withdrawn before the customer opens it. */
  static final String CHANGING = "Hanoi Changing Inn";

  /** The PMS cannot read its rooms. */
  static final String OFFLINE = "Hanoi Offline Inn";

  private static final Room DOUBLE =
      new Room(
          "Double Room",
          RoomType.DOUBLE_BED,
          Set.of(Amenity.FREE_WIFI, Amenity.AIR_CONDITIONING, Amenity.PRIVATE_BATHROOM),
          4,
          48);
  private static final Room TWIN =
      new Room("Twin Room", RoomType.SINGLE_TWIN_BED, Set.of(Amenity.KITCHEN), 6, 36);
  private static final Room FAMILY =
      new Room(
          "Family Double Room",
          RoomType.DOUBLE_BED,
          Set.of(Amenity.FREE_WIFI, Amenity.KITCHEN, Amenity.WASHING_MACHINE),
          2,
          72);
  private static final Room BUNK =
      new Room("Bunk Room", RoomType.BUNK_BED, Set.of(Amenity.FREE_WIFI), 12, 11);

  static final List<FixturePmsHotel> ALL =
      List.of(
          hotel(City.BANGKOK, "Bangkok River Hotel", Category.HOTEL, DOUBLE, TWIN),
          hotel(City.BANGKOK, "Bangkok Station Hostel", Category.MOTEL_HOSTEL, BUNK),
          hotel(City.DA_NANG, "Da Nang Beach Resort", Category.RESORT, DOUBLE, FAMILY),
          hotel(City.DA_NANG, "Da Nang Bridge Homestay", Category.HOMESTAY, TWIN),
          hotel(City.HANOI, "Hanoi Backpackers Hostel", Category.MOTEL_HOSTEL, BUNK),
          hotel(City.HANOI, "Hanoi Cathedral Hotel", Category.HOTEL, DOUBLE),
          hotel(City.HANOI, CHANGING, Category.MOTEL_HOSTEL, DOUBLE, TWIN),
          hotel(City.HANOI, "Hanoi Garden Homestay", Category.HOMESTAY, FAMILY),
          hotel(City.HANOI, "Hanoi Lake Hotel", Category.HOTEL, FAMILY, DOUBLE, TWIN),
          hotel(City.HANOI, "Hanoi May House", Category.HOMESTAY, DOUBLE),
          hotel(City.HANOI, OFFLINE, Category.MOTEL_HOSTEL, DOUBLE),
          hotel(City.HANOI, "Hanoi Old Quarter Hotel", Category.HOTEL, DOUBLE, TWIN),
          hotel(City.HANOI, "Hanoi Sen Retreat", Category.RESORT, DOUBLE),
          hotel(City.HANOI, "Hanoi Tre Residence", Category.HOMESTAY, FAMILY),
          hotel(City.HANOI, "Hanoi West Lake Resort", Category.RESORT, FAMILY, DOUBLE),
          hotel(City.HANOI, WITHDRAWN, Category.MOTEL_HOSTEL, DOUBLE));

  private static FixturePmsHotel hotel(City city, String name, Category category, Room... rooms) {
    return new FixturePmsHotel(city, name, category, List.of(rooms));
  }

  static Stream<FixturePmsHotel> in(City city) {
    return ALL.stream().filter(hotel -> hotel.city() == city);
  }

  String id() {
    return id("hotel");
  }

  String branchId() {
    return id("branch");
  }

  String roomId(Room room) {
    return id("room/" + room.name());
  }

  private String id(String part) {
    return UUID.nameUUIDFromBytes(("pms/" + name + "/" + part).getBytes(UTF_8)).toString();
  }
}
