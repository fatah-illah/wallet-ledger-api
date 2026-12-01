package io.github.fatahillah.walletledger.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Minimal real-HTTP client for integration tests (goes through the full filter chain). */
public final class ApiClient {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final HttpClient http = HttpClient.newHttpClient();
  private final int port;

  public ApiClient(int port) {
    this.port = port;
  }

  public Response get(String path, @Nullable String token) {
    return send(request(path, token).GET());
  }

  /**
   * POST with a fresh random Idempotency-Key, so every call is a new, independent request
   * (endpoints that don't use the header ignore it). Use {@link #postWithKey} to control the key.
   */
  public Response post(String path, String json, @Nullable String token) {
    return postWithKey(path, json, token, UUID.randomUUID().toString());
  }

  /** POST with exactly this Idempotency-Key, or with no such header when {@code key} is null. */
  public Response postWithKey(
      String path, String json, @Nullable String token, @Nullable String key) {
    HttpRequest.Builder builder =
        request(path, token)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json));
    if (key != null) {
      builder.header("Idempotency-Key", key);
    }
    return send(builder);
  }

  /** Registers a fresh user with a unique email and returns the auth response body. */
  public JsonNode registerNewUser(String password) {
    String email = "user-" + UUID.randomUUID() + "@test.local";
    Response r =
        post(
            "/api/v1/auth/register",
            """
            {"email":"%s","password":"%s","fullName":"Test User"}\
            """
                .formatted(email, password),
            null);
    if (r.status() != 201) {
      throw new IllegalStateException("register failed: " + r.status() + " " + r.body());
    }
    return r.json();
  }

  /** Logs in and returns the access token. */
  public String login(String email, String password) {
    Response r =
        post(
            "/api/v1/auth/login",
            """
            {"email":"%s","password":"%s"}\
            """
                .formatted(email, password),
            null);
    if (r.status() != 200) {
      throw new IllegalStateException("login failed: " + r.status());
    }
    return r.json().get("accessToken").asString();
  }

  public String loginAsAdmin() {
    return login(IntegrationTest.ADMIN_EMAIL, IntegrationTest.ADMIN_PASSWORD);
  }

  private HttpRequest.Builder request(String path, @Nullable String token) {
    var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    if (token != null) {
      builder.header("Authorization", "Bearer " + token);
    }
    return builder;
  }

  private Response send(HttpRequest.Builder builder) {
    try {
      return new Response(http.send(builder.build(), HttpResponse.BodyHandlers.ofString()));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  public record Response(HttpResponse<String> raw) {
    public int status() {
      return raw.statusCode();
    }

    public String body() {
      return raw.body();
    }

    public JsonNode json() {
      return JSON.readTree(raw.body());
    }

    public @Nullable String header(String name) {
      return raw.headers().firstValue(name).orElse(null);
    }
  }
}
