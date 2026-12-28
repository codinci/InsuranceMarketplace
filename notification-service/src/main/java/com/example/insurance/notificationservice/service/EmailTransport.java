package com.example.insurance.notificationservice.service;

import com.example.insurance.notificationservice.config.EmailProperties;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.UUID;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

/** Hands an email to the local mail sandbox (ADR-033). */
@Component
public class EmailTransport {

  private static final String TIMEOUT_MS = "5000";

  private final EmailProperties properties;
  private final JavaMailSenderImpl sender = new JavaMailSenderImpl();

  public EmailTransport(EmailProperties properties) {
    this.properties = properties;
    sender.setHost(properties.smtpHost());
    sender.setPort(properties.smtpPort());
    Properties timeouts = new Properties();
    timeouts.setProperty("mail.smtp.connectiontimeout", TIMEOUT_MS);
    timeouts.setProperty("mail.smtp.timeout", TIMEOUT_MS);
    timeouts.setProperty("mail.smtp.writetimeout", TIMEOUT_MS);
    sender.setJavaMailProperties(timeouts);
  }

  /**
   * Returns once the mail server has accepted the message. The Message-ID comes from the
   * notification, so a repeat after a crash is recognisable as the same message.
   *
   * @throws org.springframework.mail.MailException if it was not accepted; its text can name the
   *     recipient, so callers must not log it
   */
  public void send(UUID notificationId, String eventType, String email) {
    MimeMessage message = sender.createMimeMessage();
    try {
      MimeMessageHelper helper = new MimeMessageHelper(message, StandardCharsets.UTF_8.name());
      helper.setFrom(properties.from());
      helper.setTo(email);
      helper.setSubject(EmailMessages.subject(eventType));
      helper.setText(EmailMessages.text(eventType, properties.link()));
      message.setHeader("Message-ID", "<" + notificationId + "@notifications.example.com>");
    } catch (MessagingException ex) {
      throw new MailPreparationException(ex);
    }
    sender.send(message);
  }
}
