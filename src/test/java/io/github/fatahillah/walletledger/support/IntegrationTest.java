package io.github.fatahillah.walletledger.support;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * Full application on a random port, backed by the shared PostgreSQL Testcontainer. All integration
 * tests use the same properties so they share one cached Spring context.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "app.admin.email=" + IntegrationTest.ADMIN_EMAIL,
      "app.admin.password=" + IntegrationTest.ADMIN_PASSWORD
    })
@Import(TestcontainersConfiguration.class)
public @interface IntegrationTest {
  String ADMIN_EMAIL = "admin@test.local";
  String ADMIN_PASSWORD = "test-admin-password-1";
}
