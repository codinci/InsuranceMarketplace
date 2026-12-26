package com.example.insurance.policyservice.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A stand-in for claim-service's claim count over real HTTP (ADR-028), so tests cover the client,
 * its token, retry and circuit breaker. A policy has no claims unless a test says otherwise.
 */
public final class ClaimServiceStub {

  /** One request for a policy's claim count. */
  public record Received(String authorization, UUID policyId) {}

  private static final String PREFIX = "/internal/policies/";
  private static final String SUFFIX = "/claim-evidence";

  private final HttpServer server;
  private final ExecutorService workers;
  private final Map<UUID, Long> claims = new ConcurrentHashMap<>();
  private final Map<UUID, Runnable> beforeCounting = new ConcurrentHashMap<>();
  private final List<Received> received = new CopyOnWriteArrayList<>();
  private final AtomicInteger failuresLeft = new AtomicInteger();
  private volatile int failureStatus = 503;
  private volatile boolean down;
  private volatile String fixedBody;

  private ClaimServiceStub(HttpServer server, ExecutorService workers) {
    this.server = server;
    this.workers = workers;
  }

  public static ClaimServiceStub start() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      ExecutorService workers =
          Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task, "claim-service-stub");
            thread.setDaemon(true);
            return thread;
          });
      ClaimServiceStub stub = new ClaimServiceStub(server, workers);
      server.setExecutor(workers);
      server.createContext(PREFIX, stub::answer);
      server.start();
      return stub;
    } catch (IOException e) {
      throw new IllegalStateException("Could not start the claim-service stub", e);
    }
  }

  public void stop() {
    server.stop(0);
    workers.shutdownNow();
  }

  public String baseUrl() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  /** Every call answers 503 until {@link #up()}. */
  public void down() {
    down = true;
  }

  public void up() {
    down = false;
    failuresLeft.set(0);
    fixedBody = null;
  }

  /** The next {@code count} calls answer {@code status}, then calls succeed again. */
  public void failNext(int count, int status) {
    failureStatus = status;
    failuresLeft.set(count);
  }

  /** Answers 200 with this body whatever is asked, until {@link #up()}. */
  public void answerWith(String body) {
    fixedBody = body;
  }

  /** claim-service has {@code count} submitted claims for the policy. */
  public void submitted(UUID policyId, long count) {
    claims.put(policyId, count);
  }

  /** Runs once when the next question about the policy arrives, before the claims are counted. */
  public void beforeCounting(UUID policyId, Runnable action) {
    beforeCounting.put(policyId, action);
  }

  public List<Received> received(UUID policyId) {
    return received.stream().filter(r -> r.policyId().equals(policyId)).toList();
  }

  private void answer(HttpExchange exchange) throws IOException {
    String path = exchange.getRequestURI().getPath();
    if (!path.endsWith(SUFFIX)) {
      respond(exchange, 404, "{\"code\":\"NOT_FOUND\"}");
      return;
    }
    UUID policyId =
        UUID.fromString(path.substring(PREFIX.length(), path.length() - SUFFIX.length()));
    received.add(new Received(exchange.getRequestHeaders().getFirst("Authorization"), policyId));
    if (down) {
      respond(exchange, 503, "{\"code\":\"UNAVAILABLE\"}");
      return;
    }
    if (failuresLeft.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
      respond(exchange, failureStatus, "{\"code\":\"INJECTED\"}");
      return;
    }
    if (fixedBody != null) {
      respond(exchange, 200, fixedBody);
      return;
    }
    Runnable action = beforeCounting.remove(policyId);
    if (action != null) {
      action.run();
    }
    respond(
        exchange,
        200,
        "{\"policyId\":\""
            + policyId
            + "\",\"submittedClaims\":"
            + claims.getOrDefault(policyId, 0L)
            + "}");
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
