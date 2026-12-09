package io.roomscanner.customer.reviews.domain;

import static io.roomscanner.customer.reviews.domain.RatingCategory.*;
import static io.roomscanner.customer.reviews.domain.StarBand.*;

/** Initial catalogue from the pinned OpenAPI feedback-options example. */
public enum FeedbackOption {
    SERVICE_SLOW(SERVICE, LOW, "Staff were slow to respond"),
    SERVICE_FOOD_POOR(SERVICE, LOW, "The food was poor"),
    SERVICE_ADEQUATE(SERVICE, MEDIUM, "The service was adequate"),
    SERVICE_FOOD_OK(SERVICE, MEDIUM, "The food was okay"),
    SERVICE_FOOD_DELICIOUS(SERVICE, HIGH, "The food is delicious"),
    SERVICE_CONVENIENT(SERVICE, HIGH, "The services are highly convenient and efficient"),
    STAFF_RUDE(FRIENDLINESS, LOW, "Staff were unfriendly"),
    STAFF_UNHELPFUL(FRIENDLINESS, LOW, "Staff did not help with requests"),
    STAFF_POLITE(FRIENDLINESS, MEDIUM, "Staff were polite"),
    STAFF_AVAILABLE(FRIENDLINESS, MEDIUM, "Staff were around when needed"),
    STAFF_WELCOMING(FRIENDLINESS, HIGH, "The host was very welcoming"),
    STAFF_HELPFUL(FRIENDLINESS, HIGH, "Staff went out of their way to help"),
    ROOM_DIRTY(ROOM, LOW, "The room was not clean"),
    ROOM_NOISY(ROOM, LOW, "The room was noisy"),
    ROOM_BASIC(ROOM, MEDIUM, "The room was basic but fine"),
    ROOM_AS_PICTURED(ROOM, MEDIUM, "The room matched the photos"),
    ROOM_CLEAN(ROOM, HIGH, "The room was spotless"),
    ROOM_COMFORTABLE(ROOM, HIGH, "The bed was very comfortable");

    private final RatingCategory category;
    private final StarBand band;
    private final String label;

    FeedbackOption(RatingCategory category, StarBand band, String label) {
        this.category = category;
        this.band = band;
        this.label = label;
    }

    public RatingCategory category() { return category; }
    public StarBand band() { return band; }
    public String label() { return label; }
}
