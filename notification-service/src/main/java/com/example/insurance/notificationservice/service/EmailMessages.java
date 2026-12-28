package com.example.insurance.notificationservice.service;

import com.example.insurance.events.EventTypes;
import java.net.URI;

/**
 * What an email says (ADR-033): which part of the account has news, and where to read it. Never the
 * notification's own text, an outcome, a number, an amount or a name. Mail is not private, and
 * nobody has confirmed that the registered address belongs to the customer.
 */
final class EmailMessages {

  private EmailMessages() {
    // Pure functions only; not instantiable.
  }

  static String subject(String eventType) {
    return switch (eventType) {
      case EventTypes.USER_REGISTERED -> "Your account is ready";
      case EventTypes.POLICY_ACTIVATED, EventTypes.POLICY_CANCELLED, EventTypes.POLICY_EXPIRED ->
          "An update about your policy";
      case EventTypes.PREMIUM_PAID,
          EventTypes.PREMIUM_FAILED,
          EventTypes.REFUND_SUCCEEDED,
          EventTypes.REFUND_FAILED ->
          "An update about your payment";
      case EventTypes.CLAIM_SUBMITTED,
          EventTypes.CLAIM_INFO_REQUESTED,
          EventTypes.CLAIM_APPROVED,
          EventTypes.CLAIM_REJECTED,
          EventTypes.PAYOUT_SUCCEEDED,
          EventTypes.PAYOUT_FAILED ->
          "An update about your claim";
      default -> "You have a new message";
    };
  }

  static String text(String eventType, URI frontend) {
    return subject(eventType)
        + ".\n\nThe details are in your inbox. Sign in to read them:\n"
        + frontend
        + "#/inbox\n\nWe leave details out of emails to protect your privacy.\n"
        + "If you did not open an account with this address, ignore this message.\n";
  }
}
