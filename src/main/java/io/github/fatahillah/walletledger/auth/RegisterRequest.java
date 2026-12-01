package io.github.fatahillah.walletledger.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
    @NotBlank @Email @Size(max = 254) String email,
    @NotBlank @Size(min = 12, max = 128) String password,
    @NotBlank @Size(max = 100) String fullName) {

  /** Never print the password. */
  @Override
  public String toString() {
    return "RegisterRequest[email=" + email + ", password=<redacted>, fullName=" + fullName + "]";
  }
}
