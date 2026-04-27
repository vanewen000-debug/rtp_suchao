package com.susuper.javahub;

import com.susuper.javahub.config.AppProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(AppProperties.class)
public class JavaHubApplication {

    public static void main(String[] args) {
        SpringApplication.run(JavaHubApplication.class, args);
    }
}
