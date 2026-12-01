package io.github.fatahillah.walletledger.wallet;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import org.jspecify.annotations.Nullable;

public class WalletNumberFormatValidator
    implements ConstraintValidator<WalletNumberFormat, String> {

  @Override
  public boolean isValid(@Nullable String value, ConstraintValidatorContext context) {
    return value == null || WalletNumber.isValid(value);
  }
}
