package io.github.fatahillah.walletledger.common.error;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.common.security.JwtConfig;
import io.github.fatahillah.walletledger.common.security.SecurityConfig;
import io.github.fatahillah.walletledger.common.web.RequestIdFilter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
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
@Import({ErrorHandlingWebTest.TestController.class, SecurityConfig.class, JwtConfig.class})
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
