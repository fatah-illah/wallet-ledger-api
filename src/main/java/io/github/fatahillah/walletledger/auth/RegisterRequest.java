package io.github.fatahillah.walletledger.auth;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
    @Schema(example = "budi@example.com") @NotBlank @Email @Size(max = 254) String email,
    @Schema(example = "a-long-password-1", description = "12-128 characters")
        @NotBlank
        @Size(min = 12, max = 128)
        String password,
    @Schema(example = "Budi Santoso") @NotBlank @Size(max = 100) String fullName) {

  /** Never print the password. */
  @Override
  public String toString() {
    return "RegisterRequest[email=" + email + ", password=<redacted>, fullName=" + fullName + "]";
  }
}
