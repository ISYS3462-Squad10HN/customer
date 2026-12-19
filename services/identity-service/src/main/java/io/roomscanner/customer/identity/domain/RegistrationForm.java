package io.roomscanner.customer.identity.domain;

/**
 * The seven local registration fields (CP-REG-S01). Values are untrusted text exactly as the
 * inbound adapter received them; {@link RegistrationPolicy} decides whether they are valid.
 */
public record RegistrationForm(
    String email,
    String dialCode,
    String phoneNumber,
    String countryOfResidence,
    String birthday,
    String passportNumber,
    String password,
    String repeatPassword) {

  @Override
  public String toString() {
    // Never print the passwords or the passport number.
    return "RegistrationForm[email=" + email + ", countryOfResidence=" + countryOfResidence + "]";
  }
}
