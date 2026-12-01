package io.github.fatahillah.walletledger.user;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface UserRepository extends JpaRepository<User, UUID> {

  /** {@code email} must already be normalised ({@link User#normalizeEmail}). */
  Optional<User> findByEmail(String email);

  boolean existsByEmail(String email);

  /**
   * Inserts the admin only if no user has this email. ON CONFLICT makes it safe even if two
   * instances start at the same time. Returns 1 if inserted, 0 if it already existed.
   */
  @Transactional
  @Modifying
  @Query(
      value =
          """
          INSERT INTO users (id, email, password_hash, full_name, role, created_at)
          VALUES (uuidv7(), :email, :passwordHash, :fullName, 'ADMIN', now())
          ON CONFLICT (email) DO NOTHING
          """,
      nativeQuery = true)
  int insertAdminIfAbsent(
      @Param("email") String email,
      @Param("passwordHash") String passwordHash,
      @Param("fullName") String fullName);
}
