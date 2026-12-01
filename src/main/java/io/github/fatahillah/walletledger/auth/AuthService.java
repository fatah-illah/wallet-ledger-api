package io.github.fatahillah.walletledger.auth;

import io.github.fatahillah.walletledger.common.error.ApiException;
import io.github.fatahillah.walletledger.common.error.ErrorCode;
import io.github.fatahillah.walletledger.user.Role;
import io.github.fatahillah.walletledger.user.User;
import io.github.fatahillah.walletledger.user.UserRepository;
import io.github.fatahillah.walletledger.user.UserResponse;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

  static final String INVALID_CREDENTIALS_DETAIL = "Invalid email or password";

  private final UserRepository users;
  private final PasswordEncoder passwordEncoder;
  private final TokenService tokens;

  /**
   * Hash of a random password, checked when the email is unknown so that "unknown email" costs the
   * same time as "wrong password" and response timing does not reveal which emails exist.
   */
  private final String dummyHash;

  AuthService(UserRepository users, PasswordEncoder passwordEncoder, TokenService tokens) {
    this.users = users;
    this.passwordEncoder = passwordEncoder;
    this.tokens = tokens;
    this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
  }

  @Transactional
  public AuthResponse register(RegisterRequest request) {
    String email = User.normalizeEmail(request.email());
    if (users.existsByEmail(email)) {
      throw emailTaken();
    }
    User user =
        new User(email, passwordEncoder.encode(request.password()), request.fullName(), Role.USER);
    try {
      users.saveAndFlush(user);
    } catch (DataIntegrityViolationException e) { // lost a race with the same email
      throw emailTaken();
    }
    return respond(user);
  }

  @Transactional(readOnly = true)
  public AuthResponse login(LoginRequest request) {
    var user = users.findByEmail(User.normalizeEmail(request.email()));
    String hash = user.map(User::getPasswordHash).orElse(dummyHash);
    boolean passwordMatches = passwordEncoder.matches(request.password(), hash);
    if (user.isEmpty() || !passwordMatches) {
      // Identical error for unknown email and wrong password: no user enumeration.
      throw new ApiException(ErrorCode.INVALID_CREDENTIALS, INVALID_CREDENTIALS_DETAIL);
    }
    return respond(user.get());
  }

  private AuthResponse respond(User user) {
    var token = tokens.issue(user);
    return new AuthResponse(
        token.value(), "Bearer", token.expiresInSeconds(), UserResponse.from(user));
  }

  private static ApiException emailTaken() {
    return new ApiException(
        ErrorCode.EMAIL_ALREADY_REGISTERED, "An account with this email already exists");
  }
}
