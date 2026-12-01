package io.github.fatahillah.walletledger.auth;

import io.github.fatahillah.walletledger.user.UserResponse;

/**
 * @param expiresIn seconds until the access token expires
 */
public record AuthResponse(
    String accessToken, String tokenType, long expiresIn, UserResponse user) {

  /** Never print the token. */
  @Override
  public String toString() {
    return "AuthResponse[accessToken=<redacted>, tokenType=" + tokenType + ", user=" + user + "]";
  }
}
