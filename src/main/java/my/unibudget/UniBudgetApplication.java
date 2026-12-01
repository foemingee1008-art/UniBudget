package my.unibudget;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class UniBudgetApplication {

    public static void main(String[] args) {
        SpringApplication.run(UniBudgetApplication.class, args);
    }
}
