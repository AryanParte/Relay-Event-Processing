package org.relay.app.transport;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** One bounded exchange, including body consumption. This class never schedules retries. */
public final class DeadlineHttpClient implements AutoCloseable {
    private final HttpClient client;
    private final int maxResponseBytes;

    public DeadlineHttpClient(Duration connectTimeout, int maxResponseBytes) {
        if (maxResponseBytes < 1) {
            throw new IllegalArgumentException("Response limit must be positive");
        }
        this.maxResponseBytes = maxResponseBytes;
        this.client = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    public HttpResponse<byte[]> send(HttpRequest request, Duration deadline)
            throws IOException, InterruptedException {
        if (deadline.isNegative() || deadline.isZero()) {
            throw new IllegalArgumentException("Deadline must be positive");
        }
        long started = System.nanoTime();
        var future = client.sendAsync(request, ignored -> new LimitedBodySubscriber(maxResponseBytes));
        try {
            long remaining = deadline.toNanos() - (System.nanoTime() - started);
            return future.get(Math.max(0, remaining), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new HttpTimeoutException("HTTP exchange exceeded its total deadline");
        } catch (InterruptedException e) {
            future.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io) {
                throw io;
            }
            throw new IOException("HTTP exchange failed", e.getCause());
        }
    }

    @Override
    public void close() {
        client.shutdownNow();
    }

    private static final class LimitedBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private final int limit;
        private Flow.Subscription subscription;
        private long received;
        private boolean terminated;

        private LimitedBodySubscriber(int limit) {
            this.limit = limit;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return delegate.getBody();
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            delegate.onSubscribe(subscription);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            if (terminated) return;
            for (ByteBuffer buffer : buffers) {
                received += buffer.remaining();
                if (received > limit) {
                    terminated = true;
                    subscription.cancel();
                    delegate.onError(new IOException("HTTP response exceeded " + limit + " bytes"));
                    return;
                }
            }
            delegate.onNext(buffers);
        }

        @Override
        public void onError(Throwable error) {
            if (!terminated) {
                terminated = true;
                delegate.onError(error);
            }
        }

        @Override
        public void onComplete() {
            if (!terminated) {
                terminated = true;
                delegate.onComplete();
            }
        }
    }
}
