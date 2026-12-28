package com.example.insurance.notificationservice.service;

import com.example.insurance.events.user.UserRegistered;
import com.example.insurance.notificationservice.repository.CustomerContactRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Remembers where a customer's emails go (ADR-033). The address never reaches a log line. */
@Service
public class CustomerContactService {

  private static final Logger LOG = LoggerFactory.getLogger(CustomerContactService.class);

  private final CustomerContactRepository contacts;

  public CustomerContactService(CustomerContactRepository contacts) {
    this.contacts = contacts;
  }

  @Transactional
  public void remember(UserRegistered registration) {
    if (registration.email() == null || registration.email().isBlank()) {
      LOG.warn("The registration of user {} has no address; no emails.", registration.userId());
      return;
    }
    contacts.keepIfNew(registration.userId(), registration.email());
  }
}
