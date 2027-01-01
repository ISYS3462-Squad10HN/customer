package io.roomscanner.customer.engagement.tls;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;

/** Private, mutually authenticated transport for the Event and Notification handoff. */
public final class MutualTls {
  private static final int MAX_BYTES = 65536;
  private static final byte[] EMPTY = "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
  private final SSLContext context;
  private final KeyManager[] keys;
  private final X509ExtendedTrustManager trust;
  private final ConcurrentHashMap<String, HttpClient> clients = new ConcurrentHashMap<>();

  public static final class Unavailable extends RuntimeException {}

  @FunctionalInterface
  public interface Handler {
    byte[] handle(byte[] body);
  }

  private MutualTls(SSLContext context, KeyManager[] keys, X509ExtendedTrustManager trust) {
    this.context = context;
    this.keys = keys;
    this.trust = trust;
  }

  private HttpClient client(String peer) {
    return clients.computeIfAbsent(
        peer,
        expected -> {
          try {
            var tls = SSLContext.getInstance("TLS");
            tls.init(keys, new TrustManager[] {new PeerTrust(trust, expected)}, null);
            return HttpClient.newBuilder()
                .sslContext(tls)
                .sslParameters(parameters(false))
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
          } catch (GeneralSecurityException failure) {
            throw new Unavailable();
          }
        });
  }

  public static MutualTls load(Path keyStore, String keyPassword, Path trustBundle) {
    char[] key = keyPassword.toCharArray();
    try {
      var keys = read(keyStore, key);
      var trusted = KeyStore.getInstance("PKCS12");
      trusted.load(null, null);
      var certificates = CertificateFactory.getInstance("X.509");
      try (var input = Files.newInputStream(trustBundle)) {
        int index = 0;
        for (var certificate : certificates.generateCertificates(input))
          trusted.setCertificateEntry("engagement-" + index++, certificate);
        if (index == 0) throw new GeneralSecurityException("Empty trust bundle");
      }
      var km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
      km.init(keys, key);
      var tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      tm.init(trusted);
      var context = SSLContext.getInstance("TLS");
      var trust =
          Arrays.stream(tm.getTrustManagers())
              .filter(X509ExtendedTrustManager.class::isInstance)
              .map(X509ExtendedTrustManager.class::cast)
              .findFirst()
              .orElseThrow();
      context.init(km.getKeyManagers(), new TrustManager[] {trust}, null);
      return new MutualTls(context, km.getKeyManagers(), trust);
    } catch (IOException | GeneralSecurityException | RuntimeException failure) {
      throw new IllegalStateException("Private engagement TLS material is unavailable");
    } finally {
      Arrays.fill(key, (char) 0);
    }
  }

  private static KeyStore read(Path path, char[] password)
      throws IOException, GeneralSecurityException {
    var store = KeyStore.getInstance("PKCS12");
    try (var input = Files.newInputStream(path)) {
      store.load(input, password);
    }
    return store;
  }

  private static SSLParameters parameters(boolean requireClient) {
    var p = new SSLParameters();
    p.setProtocols(new String[] {"TLSv1.3", "TLSv1.2"});
    if (!requireClient) p.setEndpointIdentificationAlgorithm("HTTPS");
    p.setNeedClientAuth(requireClient);
    return p;
  }

  /** Send only to a configured HTTPS endpoint. Redirects and oversized replies are refused. */
  public byte[] post(URI target, String peer, byte[] body) {
    return post(target, peer, body, Duration.ofSeconds(10));
  }

  /** Bound the complete request and response to the caller's remaining time budget. */
  public byte[] post(URI target, String peer, byte[] body, Duration timeout) {
    if (timeout == null
        || timeout.isZero()
        || timeout.isNegative()
        || timeout.compareTo(Duration.ofSeconds(10)) > 0
        || !List.of("urn:roomscanner:service:event", "urn:roomscanner:service:notification")
            .contains(peer)
        || !"https".equals(target.getScheme())
        || target.getHost() == null
        || target.getUserInfo() != null
        || target.getRawQuery() != null
        || target.getRawFragment() != null
        || !validPath(target.getRawPath())
        || body.length > MAX_BYTES) throw new Unavailable();
    CompletableFuture<HttpResponse<byte[]>> pending = null;
    try {
      var request =
          HttpRequest.newBuilder(target)
              .timeout(timeout)
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofByteArray(body))
              .build();
      pending = client(peer).sendAsync(request, info -> new LimitedBody());
      var response = pending.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
      if (response.statusCode() != 200) throw new Unavailable();
      return response.body();
    } catch (InterruptedException interrupted) {
      if (pending != null) pending.cancel(true);
      Thread.currentThread().interrupt();
      throw new Unavailable();
    } catch (ExecutionException | TimeoutException | IllegalArgumentException failure) {
      if (pending != null) pending.cancel(true);
      throw new Unavailable();
    }
  }

  /** Completes only after the bounded response body has arrived. */
  private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
    private final CompletableFuture<byte[]> result = new CompletableFuture<>();
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private Flow.Subscription subscription;

    @Override
    public java.util.concurrent.CompletionStage<byte[]> getBody() {
      return result;
    }

    @Override
    public void onSubscribe(Flow.Subscription next) {
      subscription = next;
      next.request(1);
    }

    @Override
    public void onNext(List<ByteBuffer> buffers) {
      for (var buffer : buffers) {
        if (buffer.remaining() > MAX_BYTES - bytes.size()) {
          subscription.cancel();
          result.completeExceptionally(new Unavailable());
          return;
        }
        byte[] part = new byte[buffer.remaining()];
        buffer.get(part);
        bytes.writeBytes(part);
      }
      subscription.request(1);
    }

    @Override
    public void onError(Throwable failure) {
      result.completeExceptionally(failure);
    }

    @Override
    public void onComplete() {
      result.complete(bytes.toByteArray());
    }
  }

  public Server listen(InetSocketAddress address, String peer, String path, Handler handler) {
    if (!validPath(path) || !peer.startsWith("urn:roomscanner:service:"))
      throw new IllegalArgumentException("Invalid private engagement endpoint");
    // JDK HTTPS server timeouts must be set at JVM startup for this private listener.
    if (!boundedServerTimeout("sun.net.httpserver.maxReqTime", 10)
        || !boundedServerTimeout("sun.net.httpserver.maxRspTime", 15))
      throw new IllegalStateException("Private engagement server timeouts are required");
    try {
      var server = HttpsServer.create(address, 32);
      server.setHttpsConfigurator(
          new HttpsConfigurator(context) {
            @Override
            public void configure(HttpsParameters p) {
              p.setSSLParameters(parameters(true));
            }
          });
      var executor =
          new ThreadPoolExecutor(
              2,
              4,
              30,
              TimeUnit.SECONDS,
              new ArrayBlockingQueue<>(32),
              Thread.ofPlatform().daemon(true).name("engagement-tls-", 0).factory());
      server.setExecutor(executor);
      server.createContext(
          "/",
          exchange -> {
            try (exchange) {
              if (!(exchange instanceof HttpsExchange tls) || !peerMatches(tls, peer)) {
                reply(exchange, 403, EMPTY);
                return;
              }
              if (!"POST".equals(exchange.getRequestMethod())
                  || !path.equals(exchange.getRequestURI().getRawPath())
                  || exchange.getRequestURI().getRawQuery() != null) {
                reply(exchange, 404, EMPTY);
                return;
              }
              String type = exchange.getRequestHeaders().getFirst("Content-Type");
              String encoding = exchange.getRequestHeaders().getFirst("Content-Encoding");
              if (type == null
                  || !type.split(";", 2)[0].trim().equalsIgnoreCase("application/json")
                  || (encoding != null && !"identity".equalsIgnoreCase(encoding))) {
                reply(exchange, 415, EMPTY);
                return;
              }
              byte[] body = exchange.getRequestBody().readNBytes(MAX_BYTES + 1);
              if (body.length > MAX_BYTES) {
                reply(exchange, 413, EMPTY);
                return;
              }
              try {
                byte[] response = handler.handle(body);
                if (response == null || response.length > MAX_BYTES) reply(exchange, 503, EMPTY);
                else reply(exchange, 200, response);
              } catch (RuntimeException unavailable) {
                reply(exchange, 503, EMPTY);
              }
            } catch (IOException ignored) {
              // A disconnected peer cannot receive a response.
            }
          });
      server.start();
      return new Server(server, executor);
    } catch (IOException failure) {
      throw new IllegalStateException("Private engagement listener could not start");
    }
  }

  private static boolean validPath(String path) {
    return path != null && path.matches("/v1/[a-z-]+");
  }

  private static boolean boundedServerTimeout(String property, long maximum) {
    try {
      long value = Long.parseLong(System.getProperty(property, "-1"));
      return value > 0 && value <= maximum;
    } catch (NumberFormatException invalid) {
      return false;
    }
  }

  private static boolean identityMatches(X509Certificate cert, String expected)
      throws CertificateParsingException {
    var names = cert.getSubjectAlternativeNames();
    if (names == null) return false;
    var identities =
        names.stream()
            .filter(n -> n.size() == 2 && Integer.valueOf(6).equals(n.get(0)))
            .map(n -> String.valueOf(n.get(1)))
            .filter(n -> n.startsWith("urn:roomscanner:service:"))
            .toList();
    return identities.equals(List.of(expected));
  }

  private static boolean peerMatches(HttpsExchange exchange, String expected) {
    try {
      var certificates = exchange.getSSLSession().getPeerCertificates();
      return certificates.length > 0
          && certificates[0] instanceof X509Certificate cert
          && identityMatches(cert, expected);
    } catch (GeneralSecurityException | IOException invalid) {
      return false;
    }
  }

  /** Check the server workload during TLS negotiation, before sending any intent. */
  static final class PeerTrust extends X509ExtendedTrustManager {
    private final X509ExtendedTrustManager delegate;
    private final String expected;

    PeerTrust(X509ExtendedTrustManager delegate, String expected) {
      this.delegate = delegate;
      this.expected = expected;
    }

    private void identity(X509Certificate[] chain) throws CertificateException {
      if (chain.length == 0 || !identityMatches(chain[0], expected))
        throw new CertificateException("Unexpected engagement workload");
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String auth)
        throws CertificateException {
      delegate.checkServerTrusted(chain, auth);
      identity(chain);
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String auth, Socket socket)
        throws CertificateException {
      delegate.checkServerTrusted(chain, auth, socket);
      identity(chain);
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String auth, SSLEngine engine)
        throws CertificateException {
      delegate.checkServerTrusted(chain, auth, engine);
      identity(chain);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String auth)
        throws CertificateException {
      delegate.checkClientTrusted(chain, auth);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String auth, Socket socket)
        throws CertificateException {
      delegate.checkClientTrusted(chain, auth, socket);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String auth, SSLEngine engine)
        throws CertificateException {
      delegate.checkClientTrusted(chain, auth, engine);
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
      return delegate.getAcceptedIssuers();
    }
  }

  private static void reply(com.sun.net.httpserver.HttpExchange exchange, int status, byte[] body)
      throws IOException {
    exchange.getResponseHeaders().set("Content-Type", "application/json");
    exchange.getResponseHeaders().set("Cache-Control", "no-store");
    exchange.sendResponseHeaders(status, body.length);
    exchange.getResponseBody().write(body);
  }

  public record Server(HttpsServer server, ThreadPoolExecutor executor) implements AutoCloseable {
    public int port() {
      return server.getAddress().getPort();
    }

    @Override
    public void close() {
      server.stop(0);
      executor.shutdownNow();
    }
  }
}
