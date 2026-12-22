package io.roomscanner.customer.commerce.adapters.in;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.application.PremiumMembershipService;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("commerce-demo")
public class MembershipController {
  private final PremiumMembershipService memberships;

  public MembershipController(PremiumMembershipService memberships) {
    this.memberships = memberships;
  }

  @GetMapping("/memberships/me")
  public PremiumMembershipService.Membership get(@RequestAttribute("customerId") UUID customer) {
    return memberships.read(customer);
  }

  @PostMapping("/memberships/premium/checkout")
  @ResponseStatus(HttpStatus.CREATED)
  public PremiumMembershipService.Checkout checkout(
      @RequestAttribute("customerId") UUID customer,
      @RequestHeader("Idempotency-Key") String key,
      @RequestBody Map<String, Object> body) {
    if (body.size() != 1 || !(body.get("returnPath") instanceof String path))
      throw new CommerceError(400, "VALIDATION_FAILED", "Provide a return path.");
    return memberships.checkout(customer, key, path);
  }
}
