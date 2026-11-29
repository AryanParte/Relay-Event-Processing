package org.relay.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.relay.app.transport.DeadlineHttpClient;

class DeadlineHttpClientTest {
    private HttpServer server;
    private java.util.concurrent.ExecutorService executor;
    private DeadlineHttpClient client;
    private final CountDownLatch release = new CountDownLatch(1);

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(executor);
        server.start();
        client = new DeadlineHttpClient(Duration.ofMillis(500), 128);
    }

    @AfterEach
    void stop() {
        release.countDown();
        client.close();
        server.stop(0);
        executor.shutdownNow();
    }

    @Test
    void readsCompleteBody() throws Exception {
        server.createContext("/ok", exchange -> {
            exchange.sendResponseHeaders(200, 2);
            exchange.getResponseBody().write("ok".getBytes());
            exchange.close();
        });
        var response = client.send(request("/ok"), Duration.ofSeconds(2));
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("ok".getBytes());
    }

    @Test
    void deadlineIncludesWaitingForHeaders() {
        server.createContext("/headers", exchange -> { awaitRelease(); exchange.close(); });
        assertBoundedTimeout("/headers");
    }

    @Test
    void deadlineIncludesStalledResponseBody() {
        var bodyStarted = new CountDownLatch(1);
        server.createContext("/body", exchange -> {
            exchange.sendResponseHeaders(200, 100);
            exchange.getResponseBody().write('a');
            exchange.getResponseBody().flush();
            bodyStarted.countDown();
            awaitRelease();
            exchange.close();
        });
        assertBoundedTimeout("/body");
        assertThat(bodyStarted.getCount()).isZero();
    }

    @Test
    void boundsChunkedResponseBody() {
        server.createContext("/large", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(new byte[129]);
            exchange.close();
        });
        assertThatThrownBy(() -> client.send(request("/large"), Duration.ofSeconds(2)))
                .isInstanceOf(IOException.class).hasMessageContaining("exceeded 128 bytes");
    }

    @Test
    void interruptionReturnsWithoutWaitingForRemoteResponse() throws Exception {
        var arrived = new CountDownLatch(1);
        var failure = new AtomicReference<Throwable>();
        server.createContext("/interrupt", exchange -> {
            arrived.countDown();
            awaitRelease();
            exchange.close();
        });
        var waiting = Thread.ofVirtual().start(() -> {
            try { client.send(request("/interrupt"), Duration.ofSeconds(10)); }
            catch (Exception e) { failure.set(e); }
        });
        try {
            assertThat(arrived.await(2, TimeUnit.SECONDS)).isTrue();
            waiting.interrupt();
            waiting.join(2000);
            assertThat(waiting.isAlive()).isFalse();
            assertThat(failure.get()).isInstanceOf(InterruptedException.class);
        } finally {
            waiting.interrupt();
        }
    }

    @Test
    void doesNotRetryDroppedConnectionsOrFollowRedirects() throws Exception {
        var received = new AtomicInteger();
        server.createContext("/drop", exchange -> { received.incrementAndGet(); exchange.close(); });
        assertThatThrownBy(() -> client.send(request("/drop"), Duration.ofSeconds(2)))
                .isInstanceOf(IOException.class);
        assertThat(received).hasValue(1);
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "/drop");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        assertThat(client.send(request("/redirect"), Duration.ofSeconds(2)).statusCode()).isEqualTo(302);
        assertThat(received).hasValue(1);
    }

    private void assertBoundedTimeout(String path) {
        long start = System.nanoTime();
        assertThatThrownBy(() -> client.send(request(path), Duration.ofMillis(300)))
                .isInstanceOf(HttpTimeoutException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
    }

    private HttpRequest request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path))
                .GET().build();
    }

    private void awaitRelease() {
        try { release.await(5, TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
