package io.github.fatahillah.walletledger.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** No format rules on purpose: a malformed email must fail the same way as a wrong one. */
public record LoginRequest(
    @NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 128) String password) {

  /** Never print the password. */
  @Override
  public String toString() {
    return "LoginRequest[email=" + email + ", password=<redacted>]";
  }
}
