package com.example.insurance.common.web;

import com.example.insurance.common.problem.CommonErrorHandler;
import com.example.insurance.common.problem.SecurityErrorHandler;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * Registers the cross-cutting web pieces for every service that depends on common-starter.
 *
 * <p>Listed in {@code
 * META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports}, so Spring Boot
 * loads it automatically. Services do not need to scan this package.
 */
// Servlet applications only. A reactive gateway gets its own correlation filter from api-gateway.
@AutoConfiguration
@ConditionalOnWebApplication(type = Type.SERVLET)
public class CommonWebAutoConfiguration {

  @Bean
  FilterRegistrationBean<CorrelationIdFilter> correlationIdFilter() {
    FilterRegistrationBean<CorrelationIdFilter> registration =
        new FilterRegistrationBean<>(new CorrelationIdFilter());
    // Run first, so the id is set before any other filter or the security chain logs.
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
    return registration;
  }

  /** The fallback error format; services' own handlers run before it (see CommonErrorHandler). */
  @Bean
  CommonErrorHandler commonErrorHandler() {
    return new CommonErrorHandler();
  }

  /**
   * Only where Spring Security is on the classpath. The condition is checked by class name, so a
   * service without security never loads {@link SecurityErrorHandler}.
   */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnClass(name = "org.springframework.security.core.AuthenticationException")
  static class SecurityErrorConfiguration {

    @Bean
    SecurityErrorHandler securityErrorHandler() {
      return new SecurityErrorHandler();
    }
  }
}
