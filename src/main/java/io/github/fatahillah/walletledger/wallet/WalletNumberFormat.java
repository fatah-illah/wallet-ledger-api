package io.github.fatahillah.walletledger.wallet;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 10 digits with a valid Luhn check digit (see {@link WalletNumber}). A typo is a 400 with the
 * field named, before any lookup. {@code null} is valid here; combine with {@code @NotNull}.
 */
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = WalletNumberFormatValidator.class)
public @interface WalletNumberFormat {

  String message() default "must be a valid 10-digit wallet number";

  Class<?>[] groups() default {};

  Class<? extends Payload>[] payload() default {};
}
