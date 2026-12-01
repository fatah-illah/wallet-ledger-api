package io.github.fatahillah.walletledger.user;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Creates the admin user on startup if it does not exist yet. Idempotent: on later starts an
 * existing account is left untouched (its password is never reset from the environment).
 */
@Component
@EnableConfigurationProperties(AdminProperties.class)
public class AdminBootstrap implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

  private final AdminProperties props;
  private final UserRepository users;
  private final PasswordEncoder passwordEncoder;

  AdminBootstrap(AdminProperties props, UserRepository users, PasswordEncoder passwordEncoder) {
    this.props = props;
    this.users = users;
    this.passwordEncoder = passwordEncoder;
  }

  @Override
  public void run(ApplicationArguments args) {
    ensureAdmin();
  }

  /** Returns true if the admin was created by this call. */
  public boolean ensureAdmin() {
    String email = User.normalizeEmail(props.email());
    var existing = users.findByEmail(email);
    if (existing.isPresent()) {
      if (existing.get().getRole() != Role.ADMIN) {
        log.warn("Admin email {} belongs to a non-admin user; leaving it unchanged", email);
      } else {
        log.info("Admin user {} already exists; leaving it unchanged", email);
      }
      return false;
    }
    String hash = passwordEncoder.encode(props.password());
    boolean created = users.insertAdminIfAbsent(email, hash, props.fullName().strip()) == 1;
    log.info(created ? "Created admin user {}" : "Admin user {} was created concurrently", email);
    return created;
  }
}
