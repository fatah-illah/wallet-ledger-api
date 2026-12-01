package io.github.fatahillah.walletledger.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Random;
import org.junit.jupiter.api.Test;

class WalletNumberTest {

  @Test
  void knownLuhnValue() {
    // Payload 123456789 → Luhn check digit 7.
    assertThat(WalletNumber.isValid("1234567897")).isTrue();
    assertThat(WalletNumber.isValid("1234567890")).isFalse();
  }

  @Test
  void generatedNumbersAreTenDigitsWithNoLeadingZeroAndValid() {
    var random = new Random(42);
    for (int i = 0; i < 1_000; i++) {
      String number = WalletNumber.generate(random);
      assertThat(number).matches("[1-9][0-9]{9}");
      assertThat(WalletNumber.isValid(number)).as(number).isTrue();
    }
  }

  @Test
  void everySingleDigitTypoIsDetected() {
    var random = new Random(7);
    for (int n = 0; n < 200; n++) {
      String number = WalletNumber.generate(random);
      for (int pos = 0; pos < number.length(); pos++) {
        for (char d = '0'; d <= '9'; d++) {
          if (d == number.charAt(pos)) {
            continue;
          }
          String typo = number.substring(0, pos) + d + number.substring(pos + 1);
          assertThat(WalletNumber.isValid(typo)).as(typo).isFalse();
        }
      }
    }
  }

  @Test
  void malformedInputIsInvalid() {
    assertThat(WalletNumber.isValid("")).isFalse();
    assertThat(WalletNumber.isValid("123456789")).isFalse(); // 9 digits
    assertThat(WalletNumber.isValid("12345678970")).isFalse(); // 11 digits
    assertThat(WalletNumber.isValid("0234567897")).isFalse(); // leading zero
    assertThat(WalletNumber.isValid("12345a7897")).isFalse();
  }
}
