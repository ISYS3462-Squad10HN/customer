package io.roomscanner.customer.commerce.adapters.in;

import io.roomscanner.customer.commerce.application.PartnerCheckout;
import io.roomscanner.customer.commerce.application.PartnerCheckout.*;
import io.roomscanner.customer.commerce.application.PartnerFixtureRelay;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

/** A simulated partner, used until the PMS link is enabled. */
@RestController
@Profile("commerce-demo")
@ConditionalOnProperty(
    name = "commerce.pms.kafka.enabled",
    havingValue = "false",
    matchIfMissing = true)
@RequestMapping("/demo/partner")
public class PartnerDemoController {
  private final PartnerCheckout partner;

  private final PartnerFixtureRelay relay;

  public PartnerDemoController(PartnerCheckout partner, PartnerFixtureRelay relay) {
    this.partner = partner;
    this.relay = relay;
  }

  @PostMapping
  public Order quote(
      @RequestAttribute("customerId") UUID customer,
      @RequestHeader("Idempotency-Key") String key,
      @RequestBody QuoteRequest request) {
    return relay.exchange(customer, key, null, request, null);
  }

  @GetMapping
  public List<Order> list(@RequestAttribute("customerId") UUID customer) {
    return partner.history(customer);
  }

  @GetMapping("/link")
  public PartnerLink link() {
    return PartnerLink.SIMULATED;
  }

  @GetMapping("/{id}")
  public Order get(@RequestAttribute("customerId") UUID customer, @PathVariable UUID id) {
    return partner.get(customer, id);
  }

  @PostMapping("/{id}")
  public Order apply(
      @RequestAttribute("customerId") UUID customer,
      @PathVariable UUID id,
      @RequestHeader("Idempotency-Key") String key,
      @RequestBody Event event) {
    return relay.exchange(customer, key, id, null, event);
  }
}
