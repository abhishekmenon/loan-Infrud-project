package com.example.loansearch;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class LoanSearchApplication {
    public static void main(String[] args) { SpringApplication.run(LoanSearchApplication.class, args); }
} 