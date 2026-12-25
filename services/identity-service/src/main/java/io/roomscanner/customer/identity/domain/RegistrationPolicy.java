package io.roomscanner.customer.identity.domain;

import java.io.Serial;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Local registration rules from the pinned browser contract (CP-REG-S01–S04, M01–M04). The web app
 * applies the same rules, but this check is authoritative because direct API requests skip the UI.
 */
public final class RegistrationPolicy {
  // Contract Email: exactly one @, a dot in the domain, and only letters, digits, - and _
  // elsewhere.
  private static final Pattern EMAIL =
      Pattern.compile("^[A-Za-z0-9_-]+@[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)+$");
  // Contract Phone: international dialing code and fewer than 13 digits.
  private static final Pattern DIAL_CODE = Pattern.compile("^\\+[1-9][0-9]{0,3}$");
  private static final Pattern PHONE_NUMBER = Pattern.compile("^[0-9]{1,12}$");
  private static final Pattern COUNTRY = Pattern.compile("^[A-Z]{2}$");
  private static final Pattern ISO_DATE = Pattern.compile("^[0-9]{4}-[0-9]{2}-[0-9]{2}$");
  // Contract Password: at least 8 characters with an uppercase letter, a number and a special one.
  // As in the contract's ECMAScript pattern, '.' does not match a line break.
  private static final Pattern PASSWORD =
      Pattern.compile("^(?=.*[A-Z])(?=.*[0-9])(?=.*[^A-Za-z0-9]).{8,}$");
  private static final int EMAIL_MAX = 254;
  private static final FieldIssue EMAIL_ISSUE =
      new FieldIssue(
          "email",
          "Use one @, a dot in the domain, and only letters, digits, hyphens and underscores");
  private static final int PASSWORD_MAX = 128;
  private static final int PASSPORT_MAX = 64;
  private static final Set<String> COUNTRIES = Set.of(Locale.getISOCountries());

  /** A registration that passed every rule, with its identifiers normalised for uniqueness. */
  public record ValidRegistration(
      String email,
      String emailKey,
      String dialCode,
      String phoneNumber,
      String phoneKey,
      String countryOfResidence,
      LocalDate birthday,
      String passportNumber,
      String password) {

    public ShardId shard() {
      return ShardId.forResidence(countryOfResidence);
    }

    @Override
    public String toString() {
      return "ValidRegistration[emailKey=" + emailKey + ", country=" + countryOfResidence + "]";
    }
  }

  public static final class Invalid extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;

    private final transient List<FieldIssue> issues;

    public Invalid(List<FieldIssue> issues) {
      super("Invalid registration");
      this.issues = List.copyOf(issues);
    }

    public List<FieldIssue> issues() {
      return issues;
    }
  }

  private RegistrationPolicy() {}

  /**
   * Validates every field and reports all problems together. Birthday age limits are not part of
   * the requirement; only a real calendar date that is not in the future is required.
   *
   * @param latestToday the latest current date anywhere, so no customer's real birthday is refused
   */
  public static ValidRegistration check(RegistrationForm form, LocalDate latestToday) {
    List<FieldIssue> issues = new ArrayList<>();
    String email = form.email();
    if (!isEmail(email)) {
      issues.add(EMAIL_ISSUE);
    }
    String country = form.countryOfResidence();
    String passport = form.passportNumber();
    LocalDate birthday =
        profile(
            form.dialCode(),
            form.phoneNumber(),
            country,
            form.birthday(),
            passport,
            latestToday,
            issues);
    issues.addAll(passwordIssues(form.password(), form.repeatPassword()));
    if (!issues.isEmpty()) {
      throw new Invalid(issues);
    }
    return new ValidRegistration(
        email,
        normalizeEmail(email),
        form.dialCode(),
        form.phoneNumber(),
        phoneKey(form.dialCode(), form.phoneNumber()),
        country,
        birthday,
        passport,
        form.password());
  }

  /** The fields an SSO provider does not supply, checked by the same rules as registration. */
  public record ValidSsoProfile(
      String dialCode,
      String phoneNumber,
      String phoneKey,
      String countryOfResidence,
      LocalDate birthday,
      String passportNumber) {

    public ShardId shard() {
      return ShardId.forResidence(countryOfResidence);
    }

    @Override
    public String toString() {
      return "ValidSsoProfile[country=" + countryOfResidence + "]";
    }
  }

  /**
   * Validates the fields an SSO registration adds (CP-REG-U02). The email comes from the provider,
   * so the local email rule does not apply (CP-REG-U03), and there is no password.
   */
  public static ValidSsoProfile checkSso(
      String dialCode,
      String phoneNumber,
      String countryOfResidence,
      String birthday,
      String passportNumber,
      LocalDate latestToday) {
    List<FieldIssue> issues = new ArrayList<>();
    LocalDate date =
        profile(
            dialCode,
            phoneNumber,
            countryOfResidence,
            birthday,
            passportNumber,
            latestToday,
            issues);
    if (!issues.isEmpty()) {
      throw new Invalid(issues);
    }
    return new ValidSsoProfile(
        dialCode,
        phoneNumber,
        phoneKey(dialCode, phoneNumber),
        countryOfResidence,
        date,
        passportNumber);
  }

  /** Phone, residence, birthday and passport rules shared by local and SSO registration. */
  private static LocalDate profile(
      String dialCode,
      String phoneNumber,
      String country,
      String birthday,
      String passport,
      LocalDate latestToday,
      List<FieldIssue> issues) {
    if (dialCode == null || !DIAL_CODE.matcher(dialCode).matches()) {
      issues.add(new FieldIssue("phone.dialCode", "Use an international dialing code such as +84"));
    }
    if (phoneNumber == null || !PHONE_NUMBER.matcher(phoneNumber).matches()) {
      issues.add(new FieldIssue("phone.number", "Use 1 to 12 digits after the dialing code"));
    }
    if (country == null || !COUNTRY.matcher(country).matches() || !COUNTRIES.contains(country)) {
      issues.add(new FieldIssue("countryOfResidence", "Select a country from the list"));
    }
    LocalDate date = birthday(birthday, latestToday, issues);
    if (passport != null
        && (passport.isBlank() || passport.codePointCount(0, passport.length()) > PASSPORT_MAX)) {
      issues.add(new FieldIssue("passportNumber", "Leave empty or use up to 64 characters"));
    }
    return date;
  }

  /** Problems with a new password (CP-REG-M01), for registration and password reset. */
  public static List<FieldIssue> passwordIssues(String password, String repeatPassword) {
    List<FieldIssue> issues = new ArrayList<>();
    if (password == null
        || password.length() > PASSWORD_MAX
        || !PASSWORD.matcher(password).matches()) {
      issues.add(
          new FieldIssue(
              "password",
              "Use 8 to 128 characters with an uppercase letter, a number and a special"
                  + " character"));
    }
    if (repeatPassword == null || !repeatPassword.equals(password)) {
      issues.add(new FieldIssue("repeatPassword", "Must match the password"));
    }
    return issues;
  }

  /** True if the email has the contract's shape, so it could belong to a registered account. */
  public static boolean isEmail(String email) {
    return email != null && email.length() <= EMAIL_MAX && EMAIL.matcher(email).matches();
  }

  /** True if the phone has the contract's shape, so it could belong to a registered account. */
  public static boolean isPhone(String dialCode, String number) {
    return dialCode != null
        && number != null
        && DIAL_CODE.matcher(dialCode).matches()
        && PHONE_NUMBER.matcher(number).matches();
  }

  static boolean isDialCode(String dialCode) {
    return dialCode != null && DIAL_CODE.matcher(dialCode).matches();
  }

  static boolean isPhoneNumber(String number) {
    return number != null && PHONE_NUMBER.matcher(number).matches();
  }

  /** True for an ISO 3166-1 alpha-2 country code. */
  static boolean isCountry(String country) {
    return COUNTRIES.contains(country);
  }

  /** True if a passport number that was entered has the contract's shape. */
  static boolean isPassport(String passport) {
    return !passport.isBlank() && passport.codePointCount(0, passport.length()) <= PASSPORT_MAX;
  }

  /** Returns the uniqueness key of one email, or throws {@link Invalid}. */
  public static String requireEmailKey(String email) {
    if (!isEmail(email)) {
      throw new Invalid(List.of(EMAIL_ISSUE));
    }
    return normalizeEmail(email);
  }

  /** Email uniqueness ignores letter case (Customer-Data-Model.md, LOGIN_IDENTIFIER). */
  public static String normalizeEmail(String email) {
    return email.toLowerCase(Locale.ROOT);
  }

  public static String phoneKey(String dialCode, String number) {
    return dialCode + number;
  }

  static LocalDate birthday(String value, LocalDate latestToday, List<FieldIssue> issues) {
    if (value != null && ISO_DATE.matcher(value).matches()) {
      try {
        LocalDate date = LocalDate.parse(value);
        if (!date.isAfter(latestToday)) {
          return date;
        }
      } catch (DateTimeParseException ignored) {
        // Reported below as an invalid date.
      }
    }
    issues.add(new FieldIssue("birthday", "Enter a real date that is not in the future"));
    return null;
  }
}
