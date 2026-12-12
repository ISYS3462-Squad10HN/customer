package io.roomscanner.customer.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RegistrationPolicyTest {
  static final LocalDate TODAY = LocalDate.of(2026, 12, 12);
  static final String PASSWORD = "Synthetic1!";

  static RegistrationForm form() {
    return new RegistrationForm(
        "Minh_Nguyen@Example.com",
        "+84",
        "912345678",
        "VN",
        "1998-04-12",
        null,
        PASSWORD,
        PASSWORD);
  }

  static RegistrationForm with(String field, String value) {
    var f = form();
    return new RegistrationForm(
        field.equals("email") ? value : f.email(),
        field.equals("dialCode") ? value : f.dialCode(),
        field.equals("number") ? value : f.phoneNumber(),
        field.equals("country") ? value : f.countryOfResidence(),
        field.equals("birthday") ? value : f.birthday(),
        field.equals("passport") ? value : f.passportNumber(),
        field.equals("password") ? value : f.password(),
        field.equals("password") || field.equals("repeat") ? value : f.repeatPassword());
  }

  static List<String> fieldsRejected(RegistrationForm form) {
    try {
      RegistrationPolicy.check(form, TODAY);
      return List.of();
    } catch (RegistrationPolicy.Invalid invalid) {
      return invalid.issues().stream().map(FieldIssue::field).toList();
    }
  }

  @Test
  void acceptsTheContractExampleAndNormalisesIdentifiers() {
    var valid = RegistrationPolicy.check(form(), TODAY);
    assertThat(valid.emailKey()).isEqualTo("minh_nguyen@example.com");
    assertThat(valid.email()).isEqualTo("Minh_Nguyen@Example.com");
    assertThat(valid.phoneKey()).isEqualTo("+84912345678");
    assertThat(valid.birthday()).isEqualTo(LocalDate.of(1998, 4, 12));
    assertThat(valid.passportNumber()).isNull();
    assertThat(valid.toString()).doesNotContain(PASSWORD);
  }

  @Test
  void countryOfResidenceIsIndependentOfThePhoneCode() {
    // CP-REG-S04: a Vietnamese number with Japanese residence is valid and routes by residence.
    var valid =
        RegistrationPolicy.check(
            new RegistrationForm(
                "a@b.co", "+84", "912345678", "JP", "1998-04-12", "B1234567", PASSWORD, PASSWORD),
            TODAY);
    assertThat(valid.shard()).isEqualTo(ShardId.A);
    assertThat(valid.passportNumber()).isEqualTo("B1234567");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "no-at-sign.example.com",
        "two@@example.com",
        "a@b@example.com",
        "nodot@example",
        "space name@example.com",
        "dot.name@example.com",
        "plus+tag@example.com",
        "a@example..com",
        "@example.com",
        "a@.com",
        ""
      })
  void rejectsEmailsOutsideTheContractPattern(String email) {
    assertThat(fieldsRejected(with("email", email))).containsExactly("email");
  }

  @Test
  void emailLengthBoundaryIs254() {
    String domain = "@example.com";
    String ok = "a".repeat(254 - domain.length()) + domain;
    assertThat(fieldsRejected(with("email", ok))).isEmpty();
    assertThat(fieldsRejected(with("email", "a" + ok))).containsExactly("email");
  }

  @ParameterizedTest
  @ValueSource(strings = {"84", "+0", "+12345", "+", "+8a"})
  void rejectsInvalidDialCodes(String dialCode) {
    assertThat(fieldsRejected(with("dialCode", dialCode))).containsExactly("phone.dialCode");
  }

  @Test
  void phoneNumberHasFewerThanThirteenDigits() {
    assertThat(fieldsRejected(with("number", "1"))).isEmpty();
    assertThat(fieldsRejected(with("number", "123456789012"))).isEmpty();
    assertThat(fieldsRejected(with("number", "1234567890123"))).containsExactly("phone.number");
    assertThat(fieldsRejected(with("number", "91 234"))).containsExactly("phone.number");
    assertThat(fieldsRejected(with("number", ""))).containsExactly("phone.number");
  }

  @ParameterizedTest
  @ValueSource(strings = {"vn", "VNM", "XX", "ZZ", ""})
  void rejectsCountriesThatAreNotIsoCodes(String country) {
    assertThat(fieldsRejected(with("country", country))).containsExactly("countryOfResidence");
  }

  @Test
  void birthdayMustBeARealDateThatIsNotInTheFuture() {
    assertThat(fieldsRejected(with("birthday", TODAY.toString()))).isEmpty();
    assertThat(fieldsRejected(with("birthday", "1900-01-01"))).isEmpty();
    for (String bad :
        new String[] {TODAY.plusDays(1).toString(), "1998-02-30", "1998-4-12", "12/04/1998"}) {
      assertThat(fieldsRejected(with("birthday", bad))).as(bad).containsExactly("birthday");
    }
  }

  @Test
  void passportIsOptionalButNotBlankAndAtMost64Characters() {
    assertThat(fieldsRejected(with("passport", "P".repeat(64)))).isEmpty();
    assertThat(fieldsRejected(with("passport", "P".repeat(65)))).containsExactly("passportNumber");
    assertThat(fieldsRejected(with("passport", "   "))).containsExactly("passportNumber");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Short1!",
        "nouppercase1!",
        "NoNumber!!",
        "NoSpecial11",
        "UPPER1!\nline",
      })
  void passwordNeedsUppercaseNumberSpecialAndEightCharacters(String password) {
    assertThat(fieldsRejected(with("password", password))).containsExactly("password");
  }

  @Test
  void passwordLengthBoundaryIs128AndRepeatMustMatch() {
    String max = "Aa1!" + "x".repeat(124);
    assertThat(fieldsRejected(with("password", max))).isEmpty();
    assertThat(fieldsRejected(with("password", max + "x"))).containsExactly("password");
    assertThat(fieldsRejected(with("repeat", PASSWORD + "x"))).containsExactly("repeatPassword");
  }

  @Test
  void reportsEveryMissingRequiredFieldTogether() {
    assertThatThrownBy(
            () ->
                RegistrationPolicy.check(
                    new RegistrationForm(null, null, null, null, null, null, null, null), TODAY))
        .isInstanceOfSatisfying(
            RegistrationPolicy.Invalid.class,
            invalid ->
                assertThat(invalid.issues())
                    .extracting(FieldIssue::field)
                    .containsExactly(
                        "email",
                        "phone.dialCode",
                        "phone.number",
                        "countryOfResidence",
                        "birthday",
                        "password",
                        "repeatPassword"));
  }

  @Test
  void onlyActiveAccountsMayUsePasswordLogin() {
    assertThat(AccountStatus.PENDING_ACTIVATION.allowsPasswordLogin()).isFalse();
    assertThat(AccountStatus.ACTIVE.allowsPasswordLogin()).isTrue();
  }
}
