package com.example.insurance.policyservice.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * A stand-in for payment-service and auth-service's token endpoint over real HTTP, so tests cover
 * the client, its headers, retry and circuit breaker (M4b). Built on the JDK's own HTTP server: no
 * extra test dependency.
 */
public final class PaymentServiceStub {

  public static final String TOKEN = "stub-service-token";

  /** One request seen by {@code POST /internal/payments}. */
  public record Received(String authorization, String idempotencyKey, String body) {}

  /** A premium payment-service would list as unsettled (ADR-027). */
  public record Unsettled(UUID paymentId, UUID policyId, String status, Instant createdAt) {}

  /** One accepted {@code PUT .../settlement}. */
  public record Settled(UUID paymentId, String authorization, String body) {}

  private final HttpServer server;
  private final Map<String, UUID> paymentsByKey = new ConcurrentHashMap<>();
  private final List<Received> received = new CopyOnWriteArrayList<>();
  private final Map<UUID, Unsettled> unsettled = new ConcurrentHashMap<>();
  private final List<Settled> settled = new CopyOnWriteArrayList<>();
  private final Set<UUID> refusedSettlements = ConcurrentHashMap.newKeySet();
  private final Set<UUID> silentSettlements = ConcurrentHashMap.newKeySet();
  private final AtomicInteger silentCalls = new AtomicInteger();
  private final AtomicInteger tokenRequests = new AtomicInteger();
  private final AtomicInteger failuresLeft = new AtomicInteger();
  private final ExecutorService workers;
  private volatile CountDownLatch tokenGate = new CountDownLatch(0);
  private volatile boolean down;

  private PaymentServiceStub(HttpServer server, ExecutorService workers) {
    this.server = server;
    this.workers = workers;
  }

  public static PaymentServiceStub start() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      ExecutorService workers =
          Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task, "payment-service-stub");
            thread.setDaemon(true);
            return thread;
          });
      server.setExecutor(workers);
      PaymentServiceStub stub = new PaymentServiceStub(server, workers);
      server.createContext("/internal/service-token", stub::token);
      server.createContext("/internal/payments", stub::payments);
      server.createContext("/internal/payments/premiums", stub::premiums);
      server.start();
      return stub;
    } catch (IOException e) {
      throw new IllegalStateException("Could not start the payment-service stub", e);
    }
  }

  public void stop() {
    releaseTokens();
    server.stop(0);
    workers.shutdownNow();
  }

  public String baseUrl() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  /** Token requests are accepted but not answered until {@link #releaseTokens()}. */
  public void stallTokens() {
    tokenGate = new CountDownLatch(1);
  }

  public void releaseTokens() {
    tokenGate.countDown();
  }

  /** Every call answers 503 until {@link #up()}. */
  public void down() {
    down = true;
  }

  public void up() {
    down = false;
    failuresLeft.set(0);
  }

  /** The next {@code count} calls answer 503, then calls succeed again. */
  public void failNext(int count) {
    failuresLeft.set(count);
  }

  /** The payment id handed out for this idempotency key, or null. */
  public UUID paymentFor(String idempotencyKey) {
    return paymentsByKey.get(idempotencyKey);
  }

  /** Lists this premium as unsettled until it is settled. */
  public void unsettled(UUID paymentId, UUID policyId, String status, Instant createdAt) {
    unsettled.put(paymentId, new Unsettled(paymentId, policyId, status, createdAt));
  }

  /** Settling this premium answers 500 until {@link #acceptSettlements()}. */
  public void refuseToSettle(UUID paymentId) {
    refusedSettlements.add(paymentId);
  }

  /** Settling this premium gets no answer at all, so the caller times out. */
  public void neverAnswer(UUID paymentId) {
    silentSettlements.add(paymentId);
  }

  /** How many calls were left without an answer. */
  public int silentCalls() {
    return silentCalls.get();
  }

  public void acceptSettlements() {
    refusedSettlements.clear();
  }

  public void clearPremiums() {
    unsettled.clear();
    settled.clear();
    refusedSettlements.clear();
    silentSettlements.clear();
    silentCalls.set(0);
  }

  public List<Settled> settled() {
    return List.copyOf(settled);
  }

  public List<Received> received() {
    return List.copyOf(received);
  }

  public int tokenRequests() {
    return tokenRequests.get();
  }

  private void token(HttpExchange exchange) throws IOException {
    drain(exchange);
    tokenRequests.incrementAndGet();
    try {
      tokenGate.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return;
    }
    respond(
        exchange,
        200,
        "{\"accessToken\":\"" + TOKEN + "\",\"tokenType\":\"Bearer\",\"expiresIn\":300}");
  }

  private void payments(HttpExchange exchange) throws IOException {
    String body = drain(exchange);
    String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
    received.add(new Received(exchange.getRequestHeaders().getFirst("Authorization"), key, body));
    boolean injectedFailure = failuresLeft.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0;
    if (down || injectedFailure) {
      respond(exchange, 503, "{\"code\":\"UNAVAILABLE\"}");
      return;
    }
    UUID id = paymentsByKey.computeIfAbsent(key, k -> UUID.randomUUID());
    respond(exchange, 201, "{\"id\":\"" + id + "\",\"status\":\"PENDING\"}");
  }

  private void premiums(HttpExchange exchange) throws IOException {
    String body = drain(exchange);
    if (down) {
      respond(exchange, 503, "{\"code\":\"UNAVAILABLE\"}");
    } else if ("PUT".equals(exchange.getRequestMethod())) {
      UUID paymentId = UUID.fromString(exchange.getRequestURI().getPath().split("/")[4]);
      if (silentSettlements.contains(paymentId)) {
        // The exchange stays open; the caller gives up and closes it.
        silentCalls.incrementAndGet();
        return;
      }
      if (refusedSettlements.contains(paymentId)) {
        respond(exchange, 500, "{\"code\":\"INTERNAL_ERROR\"}");
        return;
      }
      settled.add(
          new Settled(paymentId, exchange.getRequestHeaders().getFirst("Authorization"), body));
      unsettled.remove(paymentId);
      exchange.sendResponseHeaders(204, -1);
      exchange.close();
    } else {
      respond(exchange, 200, page(exchange.getRequestURI().getQuery()));
    }
  }

  /** The same paging as payment-service: ids after {@code after}, in order, up to the limit. */
  private String page(String query) {
    String after = "";
    int limit = 0;
    for (String parameter : query.split("&")) {
      String[] pair = parameter.split("=");
      if ("after".equals(pair[0])) {
        after = pair[1];
      } else if ("limit".equals(pair[0])) {
        limit = Integer.parseInt(pair[1]);
      }
    }
    String from = after;
    return unsettled.values().stream()
        .filter(premium -> premium.paymentId().toString().compareTo(from) > 0)
        .sorted(Comparator.comparing(premium -> premium.paymentId().toString()))
        .limit(limit)
        .map(premium ->
            "{\"paymentId\":\"%s\",\"policyId\":\"%s\",\"status\":\"%s\",\"createdAt\":\"%s\"}"
                .formatted(
                    premium.paymentId(), premium.policyId(), premium.status(), premium.createdAt()))
        .collect(Collectors.joining(",", "[", "]"));
  }

  private static String drain(HttpExchange exchange) throws IOException {
    try (InputStream in = exchange.getRequestBody()) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static void respond(HttpExchange exchange, int status, String json) throws IOException {
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }
}
