package io.github.fatahillah.walletledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.support.IntegrationTest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;

@IntegrationTest
class ApplicationSmokeTest {

  @LocalServerPort int port;

  private final HttpClient http = HttpClient.newHttpClient();

  private HttpResponse<String> get(String path) throws Exception {
    return http.send(
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
        HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void healthIsUp() throws Exception {
    var response = get("/actuator/health");
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains("\"status\":\"UP\"");
  }

  @Test
  void openApiDocsAreServed() throws Exception {
    var response = get("/v3/api-docs");
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains("\"openapi\":\"3.");
  }

  @Test
  void unknownRouteReturnsProblemDetailWithRequestId() throws Exception {
    var response = get("/no-such-route");
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
    assertThat(response.body()).contains("\"code\":\"RESOURCE_NOT_FOUND\"");
    var requestId = response.headers().firstValue("X-Request-Id");
    assertThat(requestId).isPresent();
    assertThat(response.body()).contains("\"requestId\":\"" + requestId.get() + "\"");
  }

  @Test
  void swaggerUiIsServed() throws Exception {
    var response = get("/swagger-ui/index.html");
    assertThat(response.statusCode()).isEqualTo(200);
  }
}
