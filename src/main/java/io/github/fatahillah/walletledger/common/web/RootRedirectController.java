package io.github.fatahillah.walletledger.common.web;

import io.swagger.v3.oas.annotations.Hidden;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /} sends a browser to Swagger UI, so the bare host URL (e.g. a forwarded Codespaces
 * port) lands somewhere useful. Public (SecurityConfig permits exactly GET /) and hidden from the
 * OpenAPI document, since it is not part of the API.
 */
@RestController
@Hidden
class RootRedirectController {

  static final String SWAGGER_UI = "/swagger-ui.html";

  @GetMapping("/")
  ResponseEntity<Void> root() {
    return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(SWAGGER_UI)).build();
  }
}
