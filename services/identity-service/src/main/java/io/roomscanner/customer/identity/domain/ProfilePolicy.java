package io.roomscanner.customer.identity.domain;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * What a customer may change about an existing account (CP-PROFILE-S01, U01; #102). Each field
 * follows its registration rule. Email and password are never part of an edit, for local and SSO
 * accounts alike.
 */
public final class ProfilePolicy {
  public record Phone(String dialCode, String number) {
    /** The value the directory keeps unique. */
    public String key() {
      return RegistrationPolicy.phoneKey(dialCode, number);
    }

    @Override
    public String toString() {
      return "Phone[hidden]";
    }
  }

  /** The details a customer can change. */
  public record Details(
      Phone phone, String countryOfResidence, LocalDate birthday, String passportNumber) {
    @Override
    public String toString() {
      return "Details[country=" + countryOfResidence + "]";
    }
  }

  /**
   * One edit as it was sent. A null phone, country or birthday was left out. The passport number is
   * the only field that can be cleared, so it says separately whether it was sent.
   */
  public record Edit(
      Phone phone,
      String countryOfResidence,
      String birthday,
      boolean passportSent,
      String passportNumber) {
    @Override
    public String toString() {
      return "Edit[hidden]";
    }
  }

  /** An edit that passed every rule. */
  public record ValidEdit(
      Phone phone,
      String countryOfResidence,
      LocalDate birthday,
      boolean passportSent,
      String passportNumber) {

    public Details applyTo(Details current) {
      return new Details(
          phone == null ? current.phone() : phone,
          countryOfResidence == null ? current.countryOfResidence() : countryOfResidence,
          birthday == null ? current.birthday() : birthday,
          passportSent ? passportNumber : current.passportNumber());
    }

    @Override
    public String toString() {
      return "ValidEdit[hidden]";
    }
  }

  private ProfilePolicy() {}

  /**
   * Checks only the fields that were sent and reports all problems together.
   *
   * @param latestToday the latest current date anywhere, as in {@link RegistrationPolicy#check}
   * @throws RegistrationPolicy.Invalid when a field breaks its rule
   */
  public static ValidEdit check(Edit edit, LocalDate latestToday) {
    List<FieldIssue> issues = new ArrayList<>();
    Phone phone = edit.phone();
    if (phone != null && !RegistrationPolicy.isDialCode(phone.dialCode())) {
      issues.add(new FieldIssue("phone.dialCode", "Use an international dialing code such as +84"));
    }
    if (phone != null && !RegistrationPolicy.isPhoneNumber(phone.number())) {
      issues.add(new FieldIssue("phone.number", "Use 1 to 12 digits after the dialing code"));
    }
    String country = edit.countryOfResidence();
    if (country != null && !RegistrationPolicy.isCountry(country)) {
      issues.add(new FieldIssue("countryOfResidence", "Select a country from the list"));
    }
    LocalDate birthday =
        edit.birthday() == null
            ? null
            : RegistrationPolicy.birthday(edit.birthday(), latestToday, issues);
    if (edit.passportNumber() != null && !RegistrationPolicy.isPassport(edit.passportNumber())) {
      issues.add(new FieldIssue("passportNumber", "Leave empty or use up to 64 characters"));
    }
    if (!issues.isEmpty()) {
      throw new RegistrationPolicy.Invalid(issues);
    }
    return new ValidEdit(phone, country, birthday, edit.passportSent(), edit.passportNumber());
  }
}
