package com.example.insurance.policyservice.support;

import com.example.insurance.policyservice.config.BusinessCalendar;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Freeze business dates across midnight without freezing JWT expiry, jobs or network timeouts. */
@TestConfiguration
public class TestBusinessCalendar {

  private static final ZoneId ZONE = ZoneId.of("Africa/Nairobi");
  private static final Clock CLOCK = Clock.fixed(Clock.systemUTC().instant(), ZONE);
  public static final LocalDate TODAY = LocalDate.now(CLOCK);

  @Bean
  @Primary
  BusinessCalendar testCalendar() {
    return new BusinessCalendar(CLOCK, ZONE.getId());
  }
}
