package io.github.fatahillah.walletledger.user;

import io.github.fatahillah.walletledger.common.error.ApiException;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/me")
class MeController {

  private final UserRepository users;

  MeController(UserRepository users) {
    this.users = users;
  }

  @GetMapping
  UserResponse me(@AuthenticationPrincipal Jwt jwt) {
    return users
        .findById(UUID.fromString(jwt.getSubject()))
        .map(UserResponse::from)
        .orElseThrow(ApiException::notFound);
  }
}
