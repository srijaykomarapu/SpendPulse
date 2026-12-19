package com.spendpulse;

import java.util.List;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebPages implements WebMvcConfigurer {
    public static final List<String> ROUTES = List.of("/", "/login", "/signup", "/transactions",
            "/analysis", "/wheel", "/scan", "/inbox", "/insights", "/subscriptions");

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        ROUTES.forEach(path -> registry.addViewController(path).setViewName("forward:/index.html"));
    }
}
