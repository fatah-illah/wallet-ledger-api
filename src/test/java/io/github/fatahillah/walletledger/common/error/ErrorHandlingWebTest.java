package io.github.fatahillah.walletledger.common.error;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.common.security.JwtConfig;
import io.github.fatahillah.walletledger.common.security.SecurityConfig;
import io.github.fatahillah.walletledger.common.web.JsonConfig;
import io.github.fatahillah.walletledger.common.web.RequestIdFilter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Every error type must come back as application/problem+json with a stable code. */
@WebMvcTest(controllers = ErrorHandlingWebTest.TestController.class)
@Import({
  ErrorHandlingWebTest.TestController.class,
  SecurityConfig.class,
  JwtConfig.class,
  JsonConfig.class
})
@ExtendWith(OutputCaptureExtension.class)
@WithMockUser // past security, so each test reaches the controller and its error path
class ErrorHandlingWebTest {

  @Autowired MockMvcTester mvc;

  @Test
  void apiExceptionBecomesProblemWithCodeAndRequestId() {
    MvcTestResult result =
        mvc.get().uri("/test/not-found").header(RequestIdFilter.HEADER, "req-1").exchange();

    assertProblem(result, 404, "RESOURCE_NOT_FOUND");
    assertThat(result).headers().hasValue(RequestIdFilter.HEADER, "req-1");
    assertThat(result).bodyJson().extractingPath("$.requestId").isEqualTo("req-1");
  }

  @Test
  void beanValidationListsEachInvalidField() {
    MvcTestResult result =
        mvc.post()
            .uri("/test/items")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"name\":\"\",\"quantity\":0}")
            .exchange();

    assertProblem(result, 400, "VALIDATION_FAILED");
    assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("name");
    assertThat(result).bodyJson().extractingPath("$.errors[1].field").isEqualTo("quantity");
  }

  @Test
  void malformedJsonIsRejected() {
    MvcTestResult result =
        mvc.post()
            .uri("/test/items")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{not json")
            .exchange();

    assertProblem(result, 400, "MALFORMED_REQUEST");
    assertThat(result)
        .bodyJson()
        .extractingPath("$.detail")
        .isEqualTo("Request body is missing or not valid JSON");
  }

  static Stream<Arguments> unreadableBodies() {
    String invalidJson = "Request body is missing or not valid JSON";
    return Stream.of(
        // Truly invalid JSON (or no body): the generic message.
        Arguments.of("{not json", invalidJson),
        Arguments.of("", invalidJson),
        Arguments.of("{\"amount\": tru}", invalidJson),
        Arguments.of("{\"amount\": 1", invalidJson),
        // Valid JSON, wrong type or format: name the field and say what it must be.
        Arguments.of("{\"amount\":100.5}", "Field 'amount' must be a whole number"),
        Arguments.of("{\"amount\":1e3}", "Field 'amount' must be a whole number"),
        Arguments.of("{\"amount\":\"100\"}", "Field 'amount' must be a whole number"),
        Arguments.of("{\"amount\":true}", "Field 'amount' must be a whole number"),
        Arguments.of("{\"amount\":99999999999999999999}", "Field 'amount' is out of range"),
        Arguments.of("{\"ref\":\"nope\"}", "Field 'ref' must be a UUID"),
        Arguments.of("{\"color\":\"PURPLE\"}", "Field 'color' must be one of: RED, GREEN"),
        // Strict strings: numbers and booleans are not turned into text.
        Arguments.of("{\"note\":42}", "Field 'note' must be a string"),
        Arguments.of("{\"note\":1.5}", "Field 'note' must be a string"),
        Arguments.of("{\"note\":true}", "Field 'note' must be a string"),
        Arguments.of("{\"note\":{\"a\":1}}", "Field 'note' must be a string"),
        Arguments.of("{\"ref\":42}", "Field 'ref' must be a UUID"),
        Arguments.of("{\"color\":1}", "Field 'color' must be one of: RED, GREEN"),
        Arguments.of(
            "{\"lines\":[{\"amount\":1},{\"amount\":\"x\"}]}",
            "Field 'lines[1].amount' must be a whole number"),
        Arguments.of("{\"lines\":{}}", "Field 'lines' must be an array"),
        Arguments.of("[1, 2]", "Request body must be a JSON object"));
  }

  @ParameterizedTest
  @MethodSource("unreadableBodies")
  void unreadableBodyExplainsWhatIsWrongWithCodeMalformedRequest(String body, String detail) {
    MvcTestResult result =
        mvc.post()
            .uri("/test/typed")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body)
            .exchange();

    assertProblem(result, 400, "MALFORMED_REQUEST");
    assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo(detail);
  }

  @Test
  void rejectedValuesAreNeverEchoedBack() throws Exception {
    MvcTestResult result =
        mvc.post()
            .uri("/test/typed")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"ref\":\"secret-value-123\",\"amount\":\"also-secret-456\"}")
            .exchange();

    assertProblem(result, 400, "MALFORMED_REQUEST");
    assertThat(result.getResponse().getContentAsString())
        .doesNotContain("secret-value-123")
        .doesNotContain("also-secret-456");
  }

  @Test
  void wrongPathVariableTypeIsRejected() {
    assertProblem(mvc.get().uri("/test/items/abc").exchange(), 400, "MALFORMED_REQUEST");
  }

  @Test
  void wrongMethodIsRejected() {
    assertProblem(mvc.delete().uri("/test/items").exchange(), 405, "METHOD_NOT_ALLOWED");
  }

  @Test
  void wrongContentTypeIsRejected() {
    MvcTestResult result =
        mvc.post()
            .uri("/test/items")
            .contentType(MediaType.TEXT_PLAIN)
            .content("name=x")
            .exchange();

    assertProblem(result, 415, "UNSUPPORTED_MEDIA_TYPE");
  }

  @Test
  void unexpectedErrorsHideInternalsButAreLoggedWithRequestId(CapturedOutput output)
      throws Exception {
    MvcTestResult result =
        mvc.get().uri("/test/boom").header(RequestIdFilter.HEADER, "req-boom").exchange();

    assertProblem(result, 500, "INTERNAL_ERROR");
    assertThat(result.getResponse().getContentAsString()).doesNotContain("secret-internal-detail");
    assertThat(output).contains("secret-internal-detail").contains("req-boom");
  }

  private static void assertProblem(MvcTestResult result, int status, String code) {
    assertThat(result).hasStatus(status);
    assertThat(result).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
    assertThat(result).bodyJson().extractingPath("$.status").isEqualTo(status);
    assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
  }

  record CreateItem(@NotBlank String name, @Positive int quantity) {}

  enum Color {
    RED,
    GREEN
  }

  record Line(long amount) {}

  record Typed(
      @Nullable Long amount,
      @Nullable UUID ref,
      @Nullable Color color,
      @Nullable String note,
      @Nullable List<Line> lines) {}

  @RestController
  static class TestController {

    @GetMapping("/test/not-found")
    String notFound() {
      throw ApiException.notFound();
    }

    @PostMapping("/test/items")
    String create(@Valid @RequestBody CreateItem item) {
      return item.name();
    }

    @PostMapping("/test/typed")
    String typed(@RequestBody Typed body) {
      return "ok";
    }

    @GetMapping("/test/items/{id}")
    String get(@PathVariable long id) {
      return "item " + id;
    }

    @GetMapping("/test/boom")
    String boom() {
      throw new IllegalStateException("secret-internal-detail");
    }
  }
}
