package io.roomscanner.customer.reviews.adapters.in.web;

import io.roomscanner.customer.reviews.domain.FeedbackOption;
import io.roomscanner.customer.reviews.domain.RatingCategory;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class FeedbackOptionsController {
  record Option(String optionCode, String label) {}

  @GetMapping("/reviews/feedback-options")
  Map<RatingCategory, Map<String, List<Option>>> feedbackOptions() {
    var catalogue = new EnumMap<RatingCategory, Map<String, List<Option>>>(RatingCategory.class);
    for (var option : FeedbackOption.values()) {
      catalogue
          .computeIfAbsent(option.category(), category -> new LinkedHashMap<>())
          .computeIfAbsent(option.band().code(), band -> new ArrayList<>())
          .add(new Option(option.name(), option.label()));
    }
    return catalogue;
  }
}
