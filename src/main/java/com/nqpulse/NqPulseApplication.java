package com.nqpulse;

import jakarta.annotation.PostConstruct;
import java.util.OptionalInt;
import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class NqPulseApplication {

    public static final String ZONE_ID = "Asia/Kolkata";

    // nqPulse is an Indian-market system: everything (logs, scheduling, any implicit date/time use) must be IST.
    // We pin the JVM default zone as the application bean initializes so no code path picks up the host locale.
    @PostConstruct
    void forceIstDefaultTimeZone() {
        TimeZone.setDefault(TimeZone.getTimeZone(ZONE_ID));
        System.setProperty("user.timezone", ZONE_ID);
    }

    /**
     * Entry point. {@link JvmTuning} first: if this JVM lacks the flags nqPulse wants (compact object headers,
     * the AOT cache when present) the application is run in a relaunched, tuned JVM and this process exits with
     * its code; otherwise Spring Boot starts here as usual.
     */
    public static void main(String[] args) {
        OptionalInt relaunched = JvmTuning.relaunch(args);
        if (relaunched.isPresent()) {
            System.exit(relaunched.getAsInt());
        }
        SpringApplication.run(NqPulseApplication.class, args);
    }

}
