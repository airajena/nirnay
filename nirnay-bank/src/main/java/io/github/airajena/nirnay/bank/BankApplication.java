package io.github.airajena.nirnay.bank;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@EnableConfigurationProperties(BankSettings.class)
public class BankApplication {

    public static void main(String[] args) {
        SpringApplication.run(BankApplication.class, args);
    }

    @Bean(destroyMethod = "close")
    BankClock bankClock(BankSettings settings) {
        return new BankClock(Clock.systemUTC(), settings.speed());
    }
}
