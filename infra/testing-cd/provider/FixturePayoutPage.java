package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The page where a tester acts as the hotel owner. Stripe sends the owner back to {@code return}
 * after setup, and to {@code refresh} when a link has expired.
 */
final class FixturePayoutPage {
  static final String ROOT = "/partner-fixture/payouts";
  private static final int LONGEST_FORM = 64;

  private record View(String title, String text, String button) {}

  private final FixturePayoutAccounts accounts;
  private final int port;
  private HttpServer server;
  private ExecutorService workers;

  FixturePayoutPage(FixturePayoutAccounts accounts, int port) {
    this.accounts = accounts;
    this.port = port;
  }

  void start() {
    try {
      server = HttpServer.create(new InetSocketAddress(port), 0);
    } catch (IOException taken) {
      throw new UncheckedIOException(taken);
    }
    workers = Executors.newVirtualThreadPerTaskExecutor();
    server.setExecutor(workers);
    server.createContext("/", this::handle);
    server.start();
  }

  void stop() {
    server.stop(0);
    workers.shutdownNow();
  }

  int port() {
    return server.getAddress().getPort();
  }

  private void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      var headers = exchange.getResponseHeaders();
      // A redirect carries a single-use link, so nothing here may be kept or passed on.
      headers.set("Cache-Control", "no-store");
      headers.set("Referrer-Policy", "no-referrer");
      headers.set("X-Content-Type-Options", "nosniff");
      headers.set("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
      headers.set(
          "Content-Security-Policy",
          "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; frame-ancestors 'none';"
              + " form-action 'self' https://connect.stripe.com");
      var request = exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath();
      switch (request) {
        case "GET " + ROOT, "GET " + ROOT + "/return" -> show(exchange, accounts.status());
        case "GET " + ROOT + "/refresh" -> setUp(exchange, FixturePayoutAccounts.Case.NORMAL);
        case "POST " + ROOT -> setUp(exchange, chosenCase(exchange));
        default -> exchange.sendResponseHeaders(404, -1);
      }
    }
  }

  private static FixturePayoutAccounts.Case chosenCase(HttpExchange exchange) throws IOException {
    var form = new String(exchange.getRequestBody().readNBytes(LONGEST_FORM), UTF_8);
    return switch (form) {
      case "case=late" -> FixturePayoutAccounts.Case.LATE;
      case "case=repeated" -> FixturePayoutAccounts.Case.REPEATED;
      default -> FixturePayoutAccounts.Case.NORMAL;
    };
  }

  private void setUp(HttpExchange exchange, FixturePayoutAccounts.Case test) throws IOException {
    var answer = accounts.setUp(test);
    if (answer.link() == null) {
      show(exchange, answer);
      return;
    }
    exchange.getResponseHeaders().set("Location", answer.link().toASCIIString());
    exchange.sendResponseHeaders(303, -1);
  }

  private static View view(FixturePayoutAccounts.Answer answer) {
    return switch (answer.error() == null ? answer.state() : answer.error()) {
      case "NOT_STARTED" ->
          new View(
              "Payouts are not set up",
              "Set up a payout account so this hotel can receive money for its bookings.",
              "Set up payouts");
      case "ACTION_REQUIRED" ->
          new View(
              "More details are needed",
              "The payment provider needs more details before it can pay this hotel.",
              "Continue setup");
      case "IN_REVIEW" ->
          new View(
              "Your details are being checked",
              "There is nothing to do now. Check again later.",
              null);
      case "READY" ->
          new View("Payouts are ready", "This hotel can receive money for its bookings.", null);
      case "RESTRICTED" ->
          new View(
              "The payment provider stopped this account",
              "Opening setup again does not help. A person has to contact the payment provider.",
              null);
      case "ERR_REQUEST_EXPIRED" ->
          new View("That took too long", "No setup link was created. Try again.", "Try again");
      case "ERR_PAYOUT_COUNTRY_UNSUPPORTED" ->
          new View(
              "Payouts are not available in this country",
              "The Customer Portal cannot pay a provider in this country yet.",
              null);
      case "NO_ANSWER" ->
          new View(
              "The Customer Portal did not answer",
              "We do not know the payout status right now. Try again in a minute.",
              "Try setup again");
      default ->
          new View(
              "The payout status is unavailable",
              "The payment provider could not be reached, or has not confirmed the last attempt."
                  + " Try again later.",
              "Try setup again");
    };
  }

  private static void show(HttpExchange exchange, FixturePayoutAccounts.Answer answer)
      throws IOException {
    var view = view(answer);
    var form =
        """
        <form method="post" action="%s">%s<button%s>%s</button></form>
        """;
    var setUp = view.button() == null ? "" : form.formatted(ROOT, "", "", view.button());
    var late = form.formatted(ROOT, hidden("late"), " class=\"quiet\"", "Send a late request");
    var repeated =
        form.formatted(ROOT, hidden("repeated"), " class=\"quiet\"", "Send the request twice");
    var page =
        PAGE.replace("{title}", view.title())
            .replace("{text}", view.text())
            .replace("{setUp}", setUp)
            .replace("{root}", ROOT)
            .replace("{cases}", late + repeated)
            .getBytes(UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
    exchange.sendResponseHeaders(answer.error() == null ? 200 : 503, page.length);
    exchange.getResponseBody().write(page);
  }

  private static String hidden(String test) {
    return "<input type=\"hidden\" name=\"case\" value=\"%s\">".formatted(test);
  }

  private static final String PAGE =
      """
      <!doctype html>
      <html lang="en">
      <head>
      <meta charset="utf-8">
      <meta name="viewport" content="width=device-width, initial-scale=1">
      <title>{title} | Test hotel payouts</title>
      <style>
      body { margin: 0; font: 1rem/1.5 system-ui, sans-serif; color: #1c1b1a; background: #f6f4f0; }
      .notice { margin: 0; padding: .75rem 1.25rem; background: #5a3300; color: #fff; }
      main { max-width: 34rem; margin: 0 auto; padding: 2.5rem 1.25rem; }
      .hotel { margin: 0; color: #57534e; }
      h1 { margin: .25rem 0 .75rem; font-size: 1.75rem; line-height: 1.2; }
      form { margin: 1.25rem 0 .5rem; }
      button { min-height: 44px; padding: 0 1.25rem; font: inherit; font-weight: 600; cursor: pointer;
        color: #fff; background: #1d4d4f; border: 2px solid #1d4d4f; border-radius: 6px; }
      button.quiet { color: #1d4d4f; background: transparent; }
      button:hover { background: #12383a; color: #fff; }
      a { display: inline-block; padding: .65rem 0; color: #1d4d4f; }
      :focus-visible { outline: 3px solid #b45309; outline-offset: 3px; }
      details { margin-top: 2.5rem; padding-top: 1rem; border-top: 1px solid #d6d3d1; }
      summary { min-height: 44px; cursor: pointer; }
      .wait { margin: 0; font-size: .9375rem; color: #57534e; }
      </style>
      </head>
      <body>
      <p class="notice">Test page with a pretend hotel. Never enter real personal or bank details.</p>
      <main>
      <p class="hotel">Test hotel owner</p>
      <h1>{title}</h1>
      <p>{text}</p>
      {setUp}
      <p class="wait">An answer can take up to 10 seconds.</p>
      <a href="{root}">Check the status again</a>
      <details>
      <summary>Test cases</summary>
      <p>Late: the Customer Portal must refuse and create no link. Twice: only the first answer is used.</p>
      {cases}
      </details>
      </main>
      </body>
      </html>
      """;
}
