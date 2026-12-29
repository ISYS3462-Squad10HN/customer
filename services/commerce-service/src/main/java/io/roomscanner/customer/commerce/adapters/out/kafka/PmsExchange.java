package io.roomscanner.customer.commerce.adapters.out.kafka;

/** The request and response pairs agreed with the PMS. The names match the stored command kinds. */
enum PmsExchange {
  QUOTE("pms.booking.quote.request", PmsExchange.QUOTE_RESPONSE, "QuoteRequest", "Quote"),
  CREATE(
      "pms.booking.create.request", PmsExchange.CREATE_RESPONSE, "BookingRequest", "BookingResult"),
  CANCEL(
      "pms.booking.cancel.request",
      PmsExchange.CANCEL_RESPONSE,
      "CancellationRequest",
      "CancellationResult");

  static final int VERSION = 1;
  static final String QUOTE_RESPONSE = "pms.booking.quote.response";
  static final String CREATE_RESPONSE = "pms.booking.create.response";
  static final String CANCEL_RESPONSE = "pms.booking.cancel.response";
  static final String OUTCOME = "pms.booking.outcome";

  final String requestTopic;
  final String responseTopic;
  final String requestType;
  final String responseType;

  PmsExchange(String requestTopic, String responseTopic, String requestType, String responseType) {
    this.requestTopic = requestTopic;
    this.responseTopic = responseTopic;
    this.requestType = requestType;
    this.responseType = responseType;
  }
}
