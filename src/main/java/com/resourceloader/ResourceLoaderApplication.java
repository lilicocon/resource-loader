package com.resourceloader;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(LoaderProperties.class)
public class ResourceLoaderApplication {

    public static void main(String[] args) {
        SpringApplication.run(ResourceLoaderApplication.class, args);
    }
}
