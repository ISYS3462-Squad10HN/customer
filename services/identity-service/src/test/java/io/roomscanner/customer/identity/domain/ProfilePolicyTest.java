package io.roomscanner.customer.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import io.roomscanner.customer.identity.domain.ProfilePolicy.Details;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Edit;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Phone;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Profile edits (#102) with synthetic values. */
class ProfilePolicyTest {
  static final LocalDate TODAY = LocalDate.of(2026, 12, 25);
  static final Details SAVED =
      new Details(new Phone("+84", "912345678"), "VN", LocalDate.of(1998, 4, 12), "P1234567");

  static List<String> refused(Edit edit) {
    var invalid =
        catchThrowableOfType(
            RegistrationPolicy.Invalid.class, () -> ProfilePolicy.check(edit, TODAY));
    return invalid == null ? List.of() : invalid.issues().stream().map(FieldIssue::field).toList();
  }

  @Test
  void aFieldThatIsLeftOutStaysAsItIs() {
    var birthday = ProfilePolicy.check(new Edit(null, null, "1999-01-31", false, null), TODAY);

    assertThat(birthday.applyTo(SAVED))
        .isEqualTo(new Details(SAVED.phone(), "VN", LocalDate.of(1999, 1, 31), "P1234567"));

    var everything =
        ProfilePolicy.check(
            new Edit(new Phone("+82", "1012345678"), "KR", "2000-02-29", true, "K7654321"), TODAY);
    assertThat(everything.applyTo(SAVED))
        .isEqualTo(
            new Details(
                new Phone("+82", "1012345678"), "KR", LocalDate.of(2000, 2, 29), "K7654321"));
  }

  @Test
  void onlyThePassportNumberCanBeCleared() {
    var cleared = ProfilePolicy.check(new Edit(null, null, null, true, null), TODAY);

    assertThat(cleared.applyTo(SAVED))
        .isEqualTo(new Details(SAVED.phone(), "VN", SAVED.birthday(), null));
  }

  @Test
  void everyProblemIsReportedTogether() {
    var edit = new Edit(new Phone("84", "912"), "Vietnam", "2026-02-30", true, " ");

    assertThat(refused(edit))
        .containsExactly("phone.dialCode", "countryOfResidence", "birthday", "passportNumber");
  }

  @ParameterizedTest
  @CsvSource({
    "+1, 1, ''",
    "+1234, 123456789012, ''",
    "+1234, 1234567890123, phone.number",
    "+84, '', phone.number",
    "+84, 91 234, phone.number",
    "+84, , phone.number",
    "+12345, 1, phone.dialCode",
    "+01, 1, phone.dialCode",
    "84, 1, phone.dialCode",
    ", 1, phone.dialCode"
  })
  void aPhoneFollowsTheRegistrationRules(String dialCode, String number, String refused) {
    var edit = new Edit(new Phone(dialCode, number), null, null, false, null);

    assertThat(refused(edit)).isEqualTo(refused.isEmpty() ? List.of() : List.of(refused));
  }

  @ParameterizedTest
  @CsvSource({"JP, true", "TW, true", "jp, false", "XX, false", "'', false"})
  void aResidenceIsACountryFromTheList(String country, boolean accepted) {
    assertThat(refused(new Edit(null, country, null, false, null)))
        .isEqualTo(accepted ? List.of() : List.of("countryOfResidence"));
  }

  @ParameterizedTest
  @CsvSource({
    "2026-12-25, true",
    "2026-12-26, false",
    "2025-02-29, false",
    "25-12-2025, false",
    "'', false"
  })
  void aBirthdayIsARealDateThatIsNotInTheFuture(String birthday, boolean accepted) {
    assertThat(refused(new Edit(null, null, birthday, false, null)))
        .isEqualTo(accepted ? List.of() : List.of("birthday"));
  }

  @Test
  void aPassportNumberHasAtMost64Characters() {
    assertThat(refused(new Edit(null, null, null, true, "P".repeat(64)))).isEmpty();
    // Characters, not UTF-16 units, as in the contract's maxLength.
    assertThat(refused(new Edit(null, null, null, true, "𝟙".repeat(64)))).isEmpty();
    assertThat(refused(new Edit(null, null, null, true, "P".repeat(65))))
        .containsExactly("passportNumber");
  }

  @Test
  void personalDetailsAreNeverPrinted() {
    var edit = new Edit(SAVED.phone(), "VN", "1998-04-12", true, "P1234567");

    assertThat(List.of(SAVED, SAVED.phone(), edit, ProfilePolicy.check(edit, TODAY)).toString())
        .doesNotContain("912345678", "1998", "P1234567");
  }
}
