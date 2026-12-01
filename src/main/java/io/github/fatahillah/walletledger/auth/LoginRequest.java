package io.github.fatahillah.walletledger.auth;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** No format rules on purpose: a malformed email must fail the same way as a wrong one. */
public record LoginRequest(
    @Schema(example = "budi@example.com") @NotBlank @Size(max = 254) String email,
    @Schema(example = "a-long-password-1") @NotBlank @Size(max = 128) String password) {

  /** Never print the password. */
  @Override
  public String toString() {
    return "LoginRequest[email=" + email + ", password=<redacted>]";
  }
}
