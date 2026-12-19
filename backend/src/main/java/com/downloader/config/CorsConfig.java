package com.downloader.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class CorsConfig implements WebMvcConfigurer {

    @Value("${app.cors-origins:*}")
    private String[] corsOrigins;

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOrigins(corsOrigins)
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .maxAge(3600);
    }

    /** Các route của Angular: tải lại trang (F5) hoặc Google redirect về vẫn ra giao diện */
    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        for (String route : new String[]{"course", "docs", "upload", "convert", "join", "oauth-callback"}) {
            registry.addViewController("/" + route).setViewName("forward:/index.html");
        }
    }
}
