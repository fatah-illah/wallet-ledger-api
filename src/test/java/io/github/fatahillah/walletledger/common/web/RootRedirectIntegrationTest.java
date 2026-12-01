package io.github.fatahillah.walletledger.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;

/** GET / is the only new public path: a redirect to Swagger UI. Everything else is unchanged. */
@IntegrationTest
class RootRedirectIntegrationTest {

  @LocalServerPort int port;

  ApiClient api;

  @BeforeEach
  void setUp() {
    api = new ApiClient(port); // does not follow redirects
  }

  @Test
  void rootWithoutATokenRedirectsToSwaggerUi() {
    var r = api.get("/", null);

    assertThat(r.status()).isEqualTo(302);
    assertThat(r.header("Location")).endsWith("/swagger-ui.html");
  }

  @Test
  void followingTheRedirectReachesSwaggerUi() throws Exception {
    var client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
    var response =
        client.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/")).build(),
            HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains("swagger-ui");
  }

  @Test
  void protectedEndpointsStillRequireAToken() {
    var r = api.get("/api/v1/me", null);

    assertThat(r.status()).isEqualTo(401);
    assertThat(r.json().get("code").asString()).isEqualTo("UNAUTHORIZED");
  }

  @Test
  void onlyGetIsPublicAtTheRoot() {
    var post = api.postWithKey("/", "{}", null, null);

    assertThat(post.status()).isEqualTo(401);
  }

  @Test
  void theRedirectIsNotPartOfTheOpenApiDocument() {
    var doc = api.get("/v3/api-docs", null).json();

    assertThat(doc.get("paths").has("/")).isFalse();
  }
}
