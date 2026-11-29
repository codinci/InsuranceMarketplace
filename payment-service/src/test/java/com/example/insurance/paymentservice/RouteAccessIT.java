package com.example.insurance.paymentservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Every route is listed in {@code src/test/resources/security/routes.txt} with its roles, and every
 * protected route refuses an anonymous caller (PLAN section 12, M9a). A new endpoint cannot ship
 * without a line in that file.
 */
@SpringBootTest
@AutoConfigureMockMvc
class RouteAccessIT extends AbstractPaymentIT {

  private static final Path ROUTES = Path.of("src/test/resources/security/routes.txt");

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping mappings;

  @Test
  void everyMappedRouteIsListedAndEveryListedRouteIsMapped() throws IOException {
    assertThat(mappedRoutes())
        .as("routes in the app and in src/test/resources/security/routes.txt must match")
        .containsExactlyInAnyOrderElementsOf(listedRoutes().stream().map(Route::key).toList());
  }

  @Test
  void everyProtectedRouteRefusesAnAnonymousCaller() throws Exception {
    for (Route route : listedRoutes()) {
      if (route.isPublic()) {
        continue;
      }
      String path = route.pattern().replace("{}", UUID.randomUUID().toString());
      MvcResult result =
          mockMvc.perform(request(HttpMethod.valueOf(route.method()), path)).andReturn();
      assertThat(result.getResponse().getStatus())
          .as("%s should refuse an anonymous caller", route.key())
          .isEqualTo(401);
    }
  }

  private Set<String> mappedRoutes() {
    Set<String> routes = new TreeSet<>();
    for (RequestMappingInfo info : mappings.getHandlerMethods().keySet()) {
      for (String pattern : info.getPatternValues()) {
        if (isFrameworkRoute(pattern)) {
          continue;
        }
        for (RequestMethod method : info.getMethodsCondition().getMethods()) {
          routes.add(method.name() + " " + pattern.replaceAll("\\{[^}]+}", "{}"));
        }
      }
    }
    return routes;
  }

  /** Documentation and the error page are not part of the API surface. */
  private static boolean isFrameworkRoute(String pattern) {
    return pattern.startsWith("/v3/api-docs")
        || pattern.startsWith("/swagger-ui")
        || pattern.equals("/error");
  }

  private static Set<Route> listedRoutes() throws IOException {
    Set<Route> routes = new TreeSet<>(Comparator.comparing(Route::key));
    for (String line : Files.readAllLines(ROUTES)) {
      String text = line.strip();
      if (text.isEmpty() || text.startsWith("#")) {
        continue;
      }
      String[] parts = text.split("\\s+");
      routes.add(new Route(parts[0], parts[1], parts[2]));
    }
    return routes;
  }

  private record Route(String method, String pattern, String roles) {

    String key() {
      return method + " " + pattern;
    }

    boolean isPublic() {
      return "PUBLIC".equals(roles);
    }
  }
}
