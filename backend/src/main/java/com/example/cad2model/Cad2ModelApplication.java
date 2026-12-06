package com.example.cad2model;

import com.example.cad2model.config.CadProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(CadProperties.class)
public class Cad2ModelApplication {

    public static void main(String[] args) {
        SpringApplication.run(Cad2ModelApplication.class, args);
    }
}
