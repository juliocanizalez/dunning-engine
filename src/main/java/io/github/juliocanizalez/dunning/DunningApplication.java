package io.github.juliocanizalez.dunning;

import io.github.juliocanizalez.dunning.domain.RetrySchedule;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class DunningApplication {

  public static void main(String[] args) {
    SpringApplication.run(DunningApplication.class, args);
  }

  @Bean
  RetrySchedule retrySchedule(@Value("${dunning.retry-delays}") List<Duration> delays) {
    return new RetrySchedule(delays);
  }

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }
}
