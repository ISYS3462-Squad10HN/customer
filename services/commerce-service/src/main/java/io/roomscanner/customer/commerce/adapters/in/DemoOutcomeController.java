package io.roomscanner.customer.commerce.adapters.in;

import io.roomscanner.customer.commerce.application.FixtureOwnerService;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("commerce-demo")
@ConditionalOnProperty(
    name = "commerce.provider.kafka.enabled",
    havingValue = "false",
    matchIfMissing = true)
public class DemoOutcomeController {
  private final FixtureOwnerService owner;

  public DemoOutcomeController(FixtureOwnerService owner) {
    this.owner = owner;
  }

  public record Decision(String outcome) {}

  @PostMapping("/demo/bookings/{id}/outcome")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void simulate(
      @RequestAttribute("customerId") UUID customer,
      @PathVariable UUID id,
      @RequestBody Decision request) {
    if (request.outcome() == null) throw new IllegalArgumentException();
    owner.decide(customer, id, request.outcome());
  }
}
