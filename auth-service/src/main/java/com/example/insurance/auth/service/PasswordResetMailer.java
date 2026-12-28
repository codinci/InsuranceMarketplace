package com.example.insurance.auth.service;

import com.example.insurance.auth.config.PasswordResetProperties;
import java.util.Properties;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;

/**
 * Sends the reset link to the local mail sandbox (ADR-030). The token is in the link's fragment,
 * which browsers do not send to servers, so it stays out of access logs and referrers.
 */
@Component
public class PasswordResetMailer {

  private static final String TIMEOUT_MS = "5000";

  private final PasswordResetProperties properties;
  private final JavaMailSenderImpl sender = new JavaMailSenderImpl();

  public PasswordResetMailer(PasswordResetProperties properties) {
    this.properties = properties;
    sender.setHost(properties.smtpHost());
    sender.setPort(properties.smtpPort());
    Properties timeouts = new Properties();
    timeouts.setProperty("mail.smtp.connectiontimeout", TIMEOUT_MS);
    timeouts.setProperty("mail.smtp.timeout", TIMEOUT_MS);
    timeouts.setProperty("mail.smtp.writetimeout", TIMEOUT_MS);
    sender.setJavaMailProperties(timeouts);
  }

  public void send(String email, String rawToken) {
    SimpleMailMessage message = new SimpleMailMessage();
    message.setFrom(properties.from());
    message.setTo(email);
    message.setSubject("Reset your password");
    message.setText(
        "Someone asked to reset the password for this email address.\n\n"
            + "Choose a new password here. The link works once, for "
            + properties.tokenTtl().toMinutes()
            + " minutes:\n"
            + properties.link()
            + "#/reset-password?token="
            + rawToken
            + "\n\nIf this was not you, ignore this message. Your password has not changed.\n");
    sender.send(message);
  }
}
