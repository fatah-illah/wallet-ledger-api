package io.github.fatahillah.walletledger.auth;

import io.github.fatahillah.walletledger.common.openapi.OpenApiConfig;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = OpenApiConfig.TAG_AUTH)
@SecurityRequirements // public: no token needed
class AuthController {

  private final AuthService auth;

  AuthController(AuthService auth) {
    this.auth = auth;
  }

  @PostMapping("/register")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "register",
      summary = "Register a new user",
      description = "Creates a USER account and returns an access token, as login does.")
  @ApiResponse(responseCode = "201", description = "Registered; the token is ready to use")
  @ApiResponse(
      responseCode = "409",
      description = "EMAIL_ALREADY_REGISTERED",
      content =
          @Content(
              mediaType = OpenApiConfig.PROBLEM_JSON,
              schema = @Schema(ref = OpenApiConfig.PROBLEM_REF)))
  AuthResponse register(@Valid @RequestBody RegisterRequest request) {
    return auth.register(request);
  }

  @PostMapping("/login")
  @Operation(
      operationId = "login",
      summary = "Log in",
      description =
          "Returns an access token valid for 15 minutes. Unknown email and wrong password give"
              + " the same 401.")
  @ApiResponse(responseCode = "200", description = "Logged in")
  @ApiResponse(
      responseCode = "401",
      description = "INVALID_CREDENTIALS",
      content =
          @Content(
              mediaType = OpenApiConfig.PROBLEM_JSON,
              schema = @Schema(ref = OpenApiConfig.PROBLEM_REF)))
  AuthResponse login(@Valid @RequestBody LoginRequest request) {
    return auth.login(request);
  }
}
