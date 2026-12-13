package com.invariant;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

// The root package lets a single application discover each control-plane feature package.
@SpringBootApplication
public class InvariantApplication {
    public static void main(String[] args) {
        SpringApplication.run(InvariantApplication.class, args);
    }
}
