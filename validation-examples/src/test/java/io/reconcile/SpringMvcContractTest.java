package io.reconcile;

import static org.junit.Assert.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import io.reconcile.server.controller.ValidationController;
import io.reconcile.server.service.ValidationService;
import io.reconcile.web.exception.ValidationExceptionHandler;
import io.reconcile.web.security.BearerAuthenticationFilter;
import java.util.*;
import org.junit.Before;
import org.junit.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

public class SpringMvcContractTest {
  private MockMvc mvc;

  @Before
  public void setup() {
    Map<String, String> tokens = new HashMap<>();
    tokens.put("admin", "spring-admin-token");
    tokens.put("app", "spring-app-token");
    ObjectMapper mapper =
        new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    mvc =
        MockMvcBuilders.standaloneSetup(
                new ValidationController(new ValidationService(PlatformTest.database())))
            .setControllerAdvice(new ValidationExceptionHandler())
            .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
            .addFilters(new BearerAuthenticationFilter(tokens))
            .build();
  }

  @Test
  public void springMvcStrictlyRejectsMisspelledAndDuplicateFields() throws Exception {
    for (String body :
        Arrays.asList("{\"afterr\":1}", "{\"after\":0,\"after\":1}", "null", "{} {}")) {
      assertEquals(
          422,
          mvc.perform(
                  post("/outcomes")
                      .header("Authorization", "Bearer spring-admin-token")
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(body))
              .andReturn()
              .getResponse()
              .getStatus());
    }
  }

  @Test
  public void springMvcPreservesAdministratorAuthorizationAndTypedQuery() throws Exception {
    assertEquals(
        403,
        mvc.perform(
                post("/outcomes")
                    .header("Authorization", "Bearer spring-app-token")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"after\":0,\"limit\":10}"))
            .andReturn()
            .getResponse()
            .getStatus());
    org.springframework.mock.web.MockHttpServletResponse response =
        mvc.perform(
                post("/outcomes")
                    .header("Authorization", "Bearer spring-admin-token")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"after\":0,\"limit\":10}"))
            .andReturn()
            .getResponse();
    assertEquals(200, response.getStatus());
    assertEquals("[]", response.getContentAsString());
  }
}
