package com.example.insurance.notificationservice.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Loads and checks the email settings at start (ADR-033). */
@Configuration
@EnableConfigurationProperties(EmailProperties.class)
public class EmailConfig {}
