package kr.moimyeon.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@org.springframework.scheduling.annotation.EnableScheduling
@org.springframework.boot.context.properties.ConfigurationPropertiesScan
@SpringBootApplication
public class MoimyeonApplication {
    public static void main(String[] args) {
        SpringApplication.run(MoimyeonApplication.class, args);
    }
}
