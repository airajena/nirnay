package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.messaging.MessagingConfiguration;
import io.github.airajena.nirnay.payouts.files.FileSettings;
import java.time.Clock;
import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

@SpringBootApplication
@Import(MessagingConfiguration.class)
@EnableConfigurationProperties({PayoutRules.class, FileSettings.class})
public class PayoutsApplication {

    public static void main(String[] args) {
        // The driver sends the zone of the machine to PostgreSQL, which does not know every name that Windows uses.
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(PayoutsApplication.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
