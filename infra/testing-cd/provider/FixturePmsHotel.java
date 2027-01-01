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
    BERLIN("DE-BER", "Berlin", "Europe/Berlin"),
    PARIS("FR-PAR", "Paris", "Europe/Paris"),
    FR_MAR("FR-MAR", "Marseille", "Europe/Paris"),
    FR_LYS("FR-LYS", "Lyon", "Europe/Paris"),
    FR_TOU("FR-TOU", "Toulouse", "Europe/Paris"),
    FR_NIC("FR-NIC", "Nice", "Europe/Paris"),
    FR_NAN("FR-NAN", "Nantes", "Europe/Paris"),
    FR_MAN("FR-MAN", "Marne La Vallée", "Europe/Paris"),
    FR_STR("FR-STR", "Strasbourg", "Europe/Paris"),
    FR_BOR("FR-BOR", "Bordeaux", "Europe/Paris"),
    FR_MON("FR-MON", "Montpellier", "Europe/Paris"),
    FR_LIL("FR-LIL", "Lille", "Europe/Paris"),
    FR_PAI("FR-PAI", "Paris 15 Vaugirard", "Europe/Paris"),
    FR_REN("FR-REN", "Rennes", "Europe/Paris"),
    FR_REI("FR-REI", "Reims", "Europe/Paris"),
    FR_LEH("FR-LEH", "Le Havre", "Europe/Paris"),
    FR_PAS("FR-PAS", "Paris 20 Ménilmontant", "Europe/Paris"),
    FR_CER("FR-CER", "Cergy-Pontoise", "Europe/Paris"),
    FR_PAB("FR-PAB", "Paris 18 Buttes-Montmartre", "Europe/Paris"),
    FR_PAG("FR-PAG", "Paris 13 Gobelins", "Europe/Paris"),
    FR_PAU("FR-PAU", "Paris 19 Buttes-Chaumont", "Europe/Paris"),
    FR_PAE("FR-PAE", "Paris 13e Arrondissement", "Europe/Paris"),
    FR_SAI("FR-SAI", "Saint-Étienne", "Europe/Paris"),
    FR_TOL("FR-TOL", "Toulon", "Europe/Paris"),
    FR_ANG("FR-ANG", "Angers", "Europe/Paris"),
    FR_DIJ("FR-DIJ", "Dijon", "Europe/Paris"),
    FR_PAP("FR-PAP", "Paris 16 Passy", "Europe/Paris"),
    FR_PAA("FR-PAA", "Paris 17 Batignolles-Monceau", "Europe/Paris"),
    FR_GRE("FR-GRE", "Grenoble", "Europe/Paris"),
    FR_NIM("FR-NIM", "Nîmes", "Europe/Paris"),
    FR_CLE("FR-CLE", "Clermont-Ferrand", "Europe/Paris"),
    FR_AIX("FR-AIX", "Aix-en-Provence", "Europe/Paris"),
    FR_SAN("FR-SAN", "Saint-Quentin-en-Yvelines", "Europe/Paris"),
    FR_BRE("FR-BRE", "Brest", "Europe/Paris"),
    FR_LEM("FR-LEM", "Le Mans", "Europe/Paris"),
    FR_PAO("FR-PAO", "Paris 11e Arrondissement", "Europe/Paris"),
    FR_AMI("FR-AMI", "Amiens", "Europe/Paris"),
    FR_TOR("FR-TOR", "Tours", "Europe/Paris"),
    FR_LIM("FR-LIM", "Limoges", "Europe/Paris"),
    FR_PAN("FR-PAN", "Paris 12e Arrondissement", "Europe/Paris"),
    FR_PAC("FR-PAC", "Paris 11 Popincourt", "Europe/Paris"),
    FR_PAL("FR-PAL", "Paris 12 Reuilly", "Europe/Paris"),
    FR_PAV("FR-PAV", "Paris 14 Observatoire", "Europe/Paris"),
    FR_VIL("FR-VIL", "Villeurbanne", "Europe/Paris"),
    FR_BES("FR-BES", "Besançon", "Europe/Paris"),
    FR_MET("FR-MET", "Metz", "Europe/Paris"),
    FR_ORL("FR-ORL", "Orléans", "Europe/Paris"),
    FR_ROU("FR-ROU", "Rouen", "Europe/Paris"),
    FR_MUL("FR-MUL", "Mulhouse", "Europe/Paris"),
    FR_MOT("FR-MOT", "Montreuil", "Europe/Paris"),
    FR_PER("FR-PER", "Perpignan", "Europe/Paris"),
    FR_CAE("FR-CAE", "Caen", "Europe/Paris"),
    FR_BOU("FR-BOU", "Boulogne-Billancourt", "Europe/Paris"),
    FR_NAC("FR-NAC", "Nancy", "Europe/Paris"),
    FR_LYN("FR-LYN", "Lyon 03", "Europe/Paris"),
    FR_ARG("FR-ARG", "Argenteuil", "Europe/Paris"),
    FR_ROB("FR-ROB", "Roubaix", "Europe/Paris"),
    FR_TOC("FR-TOC", "Tourcoing", "Europe/Paris"),
    FR_SAT("FR-SAT", "Saint-Denis", "Europe/Paris"),
    FR_AVI("FR-AVI", "Avignon", "Europe/Paris"),
    FR_MAS("FR-MAS", "Marseille 13", "Europe/Paris"),
    FR_ASN("FR-ASN", "Asnières-sur-Seine", "Europe/Paris"),
    FR_NAT("FR-NAT", "Nanterre", "Europe/Paris"),
    FR_DUN("FR-DUN", "Dunkirk", "Europe/Paris"),
    FR_LON("FR-LON", "Lyon 08", "Europe/Paris"),
    FR_POI("FR-POI", "Poitiers", "Europe/Paris"),
    FR_VER("FR-VER", "Versailles", "Europe/Paris"),
    FR_COU("FR-COU", "Courbevoie", "Europe/Paris"),
    FR_CRE("FR-CRE", "Créteil", "Europe/Paris"),
    FR_PAT("FR-PAT", "Paris 10 Entrepôt", "Europe/Paris"),
    FR_PAD("FR-PAD", "Paris 10e Arrondissement", "Europe/Paris"),
    FR_PAF("FR-PAF", "Pau", "Europe/Paris"),
    FR_LAA("FR-LAA", "Lyon 07", "Europe/Paris"),
    FR_COL("FR-COL", "Colombes", "Europe/Paris"),
    FR_VIT("FR-VIT", "Vitry-sur-Seine", "Europe/Paris"),
    FR_AUL("FR-AUL", "Aulnay-sous-Bois", "Europe/Paris"),
    FR_MAE("FR-MAE", "Marseille 08", "Europe/Paris"),
    FR_MAI("FR-MAI", "Marseille 15", "Europe/Paris"),
    FR_MAL("FR-MAL", "Marseille 09", "Europe/Paris"),
    FR_LAR("FR-LAR", "La Rochelle", "Europe/Paris"),
    FR_CHA("FR-CHA", "Champigny-sur-Marne", "Europe/Paris"),
    FR_RUE("FR-RUE", "Rueil-Malmaison", "Europe/Paris"),
    FR_ANT("FR-ANT", "Antibes", "Europe/Paris"),
    FR_GAR("FR-GAR", "Gare", "Europe/Paris"),
    FR_SAM("FR-SAM", "Saint-Maur-des-Fossés", "Europe/Paris"),
    FR_CAN("FR-CAN", "Cannes", "Europe/Paris"),
    FR_CAL("FR-CAL", "Calais", "Europe/Paris"),
    FR_BEZ("FR-BEZ", "Béziers", "Europe/Paris"),
    FR_AUB("FR-AUB", "Aubervilliers", "Europe/Paris"),
    FR_MER("FR-MER", "Mérignac", "Europe/Paris"),
    FR_BOG("FR-BOG", "Bourges", "Europe/Paris"),
    FR_SAA("FR-SAA", "Saint-Nazaire", "Europe/Paris"),
    FR_COM("FR-COM", "Colmar", "Europe/Paris"),
    FR_MAO("FR-MAO", "Maison Blanche", "Europe/Paris"),
    FR_VAL("FR-VAL", "Valence", "Europe/Paris"),
    FR_QUI("FR-QUI", "Quimper", "Europe/Paris"),
    FR_DRA("FR-DRA", "Drancy", "Europe/Paris"),
    FR_NOI("FR-NOI", "Noisy-le-Grand", "Europe/Paris"),
    FR_VIE("FR-VIE", "Villeneuve-d'Ascq", "Europe/Paris"),
    FR_LAS("FR-LAS", "La Seyne-sur-Mer", "Europe/Paris"),
    FR_LEV("FR-LEV", "Levallois-Perret", "Europe/Paris"),
    FR_PIC("FR-PIC", "Picpus", "Europe/Paris"),
    FR_MRS("FR-MRS", "Marseille 14", "Europe/Paris"),
    FR_CHM("FR-CHM", "Chambéry", "Europe/Paris"),
    FR_ISS("FR-ISS", "Issy-les-Moulineaux", "Europe/Paris"),
    FR_NEU("FR-NEU", "Neuilly-sur-Seine", "Europe/Paris"),
    FR_TRO("FR-TRO", "Troyes", "Europe/Paris"),
    FR_JUA("FR-JUA", "Juan-les-Pins", "Europe/Paris"),
    FR_ANO("FR-ANO", "Antony", "Europe/Paris"),
    FR_LAO("FR-LAO", "La Roche-sur-Yon", "Europe/Paris"),
    FR_MRE("FR-MRE", "Marseille 12", "Europe/Paris"),
    FR_LOR("FR-LOR", "Lorient", "Europe/Paris"),
    FR_SAR("FR-SAR", "Sarcelles", "Europe/Paris"),
    FR_PES("FR-PES", "Pessac", "Europe/Paris"),
    FR_IVR("FR-IVR", "Ivry-sur-Seine", "Europe/Paris"),
    FR_EVR("FR-EVR", "Évreux", "Europe/Paris"),
    FR_VEN("FR-VEN", "Vénissieux", "Europe/Paris"),
    DE_HAM("DE-HAM", "Hamburg", "Europe/Berlin"),
    DE_MUN("DE-MUN", "Munich", "Europe/Berlin"),
    DE_KOE("DE-KOE", "Köln", "Europe/Berlin"),
    DE_FRA("DE-FRA", "Frankfurt am Main", "Europe/Berlin"),
    DE_DUE("DE-DUE", "Düsseldorf", "Europe/Berlin"),
    DE_STU("DE-STU", "Stuttgart", "Europe/Berlin"),
    DE_ESS("DE-ESS", "Essen", "Europe/Berlin"),
    DE_DOR("DE-DOR", "Dortmund", "Europe/Berlin"),
    DE_DRE("DE-DRE", "Dresden", "Europe/Berlin"),
    DE_BRE("DE-BRE", "Bremen", "Europe/Berlin"),
    DE_NUR("DE-NUR", "Nuremberg", "Europe/Berlin"),
    DE_HAN("DE-HAN", "Hannover", "Europe/Berlin"),
    DE_LEI("DE-LEI", "Leipzig", "Europe/Berlin"),
    DE_DUI("DE-DUI", "Duisburg", "Europe/Berlin"),
    DE_WAN("DE-WAN", "Wandsbek", "Europe/Berlin"),
    DE_BOC("DE-BOC", "Bochum", "Europe/Berlin"),
    DE_WUP("DE-WUP", "Wuppertal", "Europe/Berlin"),
    DE_BIE("DE-BIE", "Bielefeld", "Europe/Berlin"),
    DE_BON("DE-BON", "Bonn", "Europe/Berlin"),
    DE_HAB("DE-HAB", "Hamburg-Nord", "Europe/Berlin"),
    DE_MUE("DE-MUE", "Münster", "Europe/Berlin"),
    DE_MAN("DE-MAN", "Mannheim", "Europe/Berlin"),
    DE_HAU("DE-HAU", "Hamburg-Mitte", "Europe/Berlin"),
    DE_AUG("DE-AUG", "Augsburg", "Europe/Berlin"),
    DE_WIE("DE-WIE", "Wiesbaden", "Europe/Berlin"),
    DE_MAR("DE-MAR", "Marienthal", "Europe/Berlin"),
    DE_KAR("DE-KAR", "Karlsruhe", "Europe/Berlin"),
    DE_GEL("DE-GEL", "Gelsenkirchen", "Europe/Berlin"),
    DE_EIM("DE-EIM", "Eimsbüttel", "Europe/Berlin"),
    DE_AAC("DE-AAC", "Aachen", "Europe/Berlin"),
    DE_MOE("DE-MOE", "Mönchengladbach", "Europe/Berlin"),
    DE_KIE("DE-KIE", "Kiel", "Europe/Berlin"),
    DE_ALT("DE-ALT", "Altona", "Europe/Berlin"),
    DE_CHE("DE-CHE", "Chemnitz", "Europe/Berlin"),
    DE_BRA("DE-BRA", "Braunschweig", "Europe/Berlin"),
    DE_MAG("DE-MAG", "Magdeburg", "Europe/Berlin"),
    DE_KRE("DE-KRE", "Krefeld", "Europe/Berlin"),
    DE_HAL("DE-HAL", "Halle (Saale)", "Europe/Berlin"),
    DE_FRE("DE-FRE", "Freiburg", "Europe/Berlin"),
    DE_NEU("DE-NEU", "Neue Neustadt", "Europe/Berlin"),
    DE_MAI("DE-MAI", "Mainz", "Europe/Berlin"),
    DE_OBE("DE-OBE", "Oberhausen", "Europe/Berlin"),
    DE_ERF("DE-ERF", "Erfurt", "Europe/Berlin"),
    DE_LUE("DE-LUE", "Lübeck", "Europe/Berlin"),
    DE_HAG("DE-HAG", "Hagen", "Europe/Berlin"),
    DE_ROS("DE-ROS", "Rostock", "Europe/Berlin"),
    DE_KAS("DE-KAS", "Kassel", "Europe/Berlin"),
    DE_POT("DE-POT", "Potsdam", "Europe/Berlin"),
    DE_SAA("DE-SAA", "Saarbrücken", "Europe/Berlin"),
    DE_HMM("DE-HMM", "Hamm", "Europe/Berlin"),
    DE_MUL("DE-MUL", "Mülheim", "Europe/Berlin"),
    DE_HER("DE-HER", "Herne", "Europe/Berlin"),
    DE_HAR("DE-HAR", "Harburg", "Europe/Berlin"),
    DE_DAR("DE-DAR", "Darmstadt", "Europe/Berlin"),
    DE_OSN("DE-OSN", "Osnabrück", "Europe/Berlin"),
    DE_NEK("DE-NEK", "Neukölln", "Europe/Berlin"),
    DE_SOL("DE-SOL", "Solingen", "Europe/Berlin"),
    DE_LUD("DE-LUD", "Ludwigshafen am Rhein", "Europe/Berlin"),
    DE_LEV("DE-LEV", "Leverkusen", "Europe/Berlin"),
    DE_OLD("DE-OLD", "Oldenburg", "Europe/Berlin"),
    DE_KRU("DE-KRU", "Kreuzberg", "Europe/Berlin"),
    DE_NES("DE-NES", "Neuss", "Europe/Berlin"),
    DE_REG("DE-REG", "Regensburg", "Europe/Berlin"),
    DE_PRE("DE-PRE", "Prenzlauer Berg", "Europe/Berlin"),
    DE_HEI("DE-HEI", "Heidelberg", "Europe/Berlin"),
    DE_PAD("DE-PAD", "Paderborn", "Europe/Berlin"),
    DE_WUE("DE-WUE", "Würzburg", "Europe/Berlin"),
    DE_FUE("DE-FUE", "Fürth", "Europe/Berlin"),
    DE_CHA("DE-CHA", "Charlottenburg", "Europe/Berlin"),
    DE_WOL("DE-WOL", "Wolfsburg", "Europe/Berlin"),
    DE_SCH("DE-SCH", "Schöneberg", "Europe/Berlin"),
    DE_REC("DE-REC", "Recklinghausen", "Europe/Berlin"),
    DE_GOE("DE-GOE", "Göttingen", "Europe/Berlin"),
    DE_HEL("DE-HEL", "Heilbronn", "Europe/Berlin"),
    DE_ING("DE-ING", "Ingolstadt", "Europe/Berlin"),
    DE_ULM("DE-ULM", "Ulm", "Europe/Berlin"),
    BANGKOK("TH-BKK", "Bangkok", "Asia/Bangkok"),
    CHIANG_MAI("TH-CNX", "Chiang Mai", "Asia/Bangkok"),
    CHON_BURI("TH-CBI", "Chon Buri (Pattaya)", "Asia/Bangkok"),
    KRABI("TH-KBV", "Krabi", "Asia/Bangkok"),
    PHUKET("TH-HKT", "Phuket", "Asia/Bangkok"),
    SURAT_THANI("TH-URT", "Surat Thani (Koh Samui)", "Asia/Bangkok"),
    DA_LAT("VN-DLI", "Da Lat (Lam Dong)", "Asia/Ho_Chi_Minh"),
    DA_NANG("VN-DAD", "Da Nang", "Asia/Ho_Chi_Minh"),
    HANOI("VN-HAN", "Hanoi", "Asia/Ho_Chi_Minh"),
    HO_CHI_MINH("VN-SGN", "Ho Chi Minh City", "Asia/Ho_Chi_Minh"),
    HUE("VN-HUI", "Hue", "Asia/Ho_Chi_Minh"),
    PHU_THO("VN-PTO", "Phu Tho", "Asia/Ho_Chi_Minh");

    final String code;
    final String label;
    final String timeZone;

    String owner() {
      return code.startsWith("VN-") || code.startsWith("TH-") ? "SQUAD-9" : "SQUAD-4";
    }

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

  static final List<FixturePmsHotel> ALL = allHotels();

  private static List<FixturePmsHotel> allHotels() {
    var hotels =
        new java.util.ArrayList<>(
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
                hotel(City.HANOI, WITHDRAWN, Category.MOTEL_HOSTEL, DOUBLE),
                hotel(City.BERLIN, "Berlin Central Hotel", Category.HOTEL, DOUBLE, TWIN),
                hotel(City.PARIS, "Paris Garden Hotel", Category.HOTEL, DOUBLE, FAMILY),
                hotel(City.CHIANG_MAI, "Chiang Mai Garden Hotel", Category.HOTEL, DOUBLE, TWIN),
                hotel(City.CHON_BURI, "Pattaya Coast Resort", Category.RESORT, DOUBLE, FAMILY),
                hotel(City.KRABI, "Krabi Beach Resort", Category.RESORT, DOUBLE, TWIN),
                hotel(City.PHUKET, "Phuket Beach Hotel", Category.HOTEL, DOUBLE, FAMILY),
                hotel(City.SURAT_THANI, "Samui Garden Homestay", Category.HOMESTAY, FAMILY),
                hotel(City.DA_LAT, "Da Lat Pine Hotel", Category.HOTEL, DOUBLE, TWIN),
                hotel(
                    City.HO_CHI_MINH,
                    "Ho Chi Minh City Central Hotel",
                    Category.HOTEL,
                    DOUBLE,
                    FAMILY),
                hotel(City.HUE, "Hue Riverside Hotel", Category.HOTEL, DOUBLE, TWIN),
                hotel(City.PHU_THO, "Phu Tho Garden House", Category.HOMESTAY, FAMILY)));
    for (var city : City.values()) {
      if (hotels.stream().noneMatch(hotel -> hotel.city() == city))
        hotels.add(hotel(city, city.label + " Garden Hotel", Category.HOTEL, DOUBLE, TWIN));
    }
    return List.copyOf(hotels);
  }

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
