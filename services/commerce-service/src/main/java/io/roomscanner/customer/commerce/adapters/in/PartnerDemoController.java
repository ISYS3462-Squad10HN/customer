package io.roomscanner.customer.commerce.adapters.in;

import io.roomscanner.customer.commerce.application.PartnerCheckout;
import io.roomscanner.customer.commerce.application.PartnerCheckout.*;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("commerce-demo")
@RequestMapping("/demo/partner")
public class PartnerDemoController {
  private final PartnerCheckout partner;

  public PartnerDemoController(PartnerCheckout partner) {
    this.partner = partner;
  }

  @PostMapping
  public Order quote(
      @RequestAttribute("customerId") UUID customer,
      @RequestHeader("Idempotency-Key") String key,
      @RequestBody QuoteRequest request) {
    return partner.quote(customer, key, request);
  }

  @GetMapping
  public List<Order> list(@RequestAttribute("customerId") UUID customer) {
    return partner.history(customer);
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
    return partner.apply(customer, id, key, event);
  }
}
