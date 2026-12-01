package io.github.fatahillah.walletledger.wallet;

import java.util.random.RandomGenerator;

/**
 * Public wallet numbers: 10 digits = 9 random digits (the first never 0) + a Luhn check digit. The
 * check digit catches every single-digit typo and most swapped neighbours, so a mistyped
 * destination can be rejected before any lookup. Numbers are random, not sequential, so they don't
 * reveal how many wallets exist.
 */
public final class WalletNumber {

  public static final int LENGTH = 10;

  private WalletNumber() {}

  public static String generate(RandomGenerator random) {
    var digits = new StringBuilder(LENGTH);
    digits.append(1 + random.nextInt(9));
    for (int i = 1; i < LENGTH - 1; i++) {
      digits.append(random.nextInt(10));
    }
    return digits.append(checkDigit(digits)).toString();
  }

  public static boolean isValid(String number) {
    if (number.length() != LENGTH || number.charAt(0) == '0') {
      return false;
    }
    for (int i = 0; i < LENGTH; i++) {
      if (number.charAt(i) < '0' || number.charAt(i) > '9') {
        return false;
      }
    }
    return checkDigit(number.substring(0, LENGTH - 1)) == number.charAt(LENGTH - 1) - '0';
  }

  /** Luhn: double every second digit from the right of the payload, sum digits, round up to 10. */
  private static int checkDigit(CharSequence payload) {
    int sum = 0;
    boolean doubleIt = true;
    for (int i = payload.length() - 1; i >= 0; i--) {
      int d = payload.charAt(i) - '0';
      if (doubleIt) {
        d *= 2;
        if (d > 9) {
          d -= 9;
        }
      }
      sum += d;
      doubleIt = !doubleIt;
    }
    return (10 - sum % 10) % 10;
  }
}
