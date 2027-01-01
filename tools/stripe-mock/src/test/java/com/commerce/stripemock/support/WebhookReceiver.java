package com.commerce.stripemock.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** The webhook endpoint of a test, on a free port. It stores each request and answers as the test sets it. */
public final class WebhookReceiver implements AutoCloseable {

    /**
     * One request: the exact body and the {@code Stripe-Signature} header, as {@code constructEvent} needs them, and the
     * two other headers of api.md, section 5.2. A missing header is an empty text.
     */
    public record Delivery(String body, String signature, String contentType, String userAgent) {}

    private record Answer(int status, Duration delay) {}

    private final BlockingQueue<Delivery> deliveries = new LinkedBlockingQueue<>();
    /** One entry for each of the next requests. Without an entry, the two fields below decide. */
    private final Queue<Answer> nextAnswers = new ConcurrentLinkedQueue<>();

    private final HttpServer server;
    // A late answer must not hold up the next request.
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private volatile int answerStatus = 200;
    private volatile Duration answerDelay = Duration.ZERO;

    private WebhookReceiver(HttpServer server) {
        this.server = server;
    }

    public static WebhookReceiver start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            WebhookReceiver receiver = new WebhookReceiver(server);
            server.createContext("/webhooks/stripe", receiver::receive);
            server.setExecutor(receiver.threads);
            server.start();
            return receiver;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    public URI url() {
        InetSocketAddress address = server.getAddress();
        return URI.create("http://" + address.getHostString() + ":" + address.getPort() + "/webhooks/stripe");
    }

    /**
     * The answer of one request only. A second call sets the answer of the request after it. A test uses this for "fails
     * once": it does not have to change the answer before a fast retry arrives.
     */
    public void answerNextWith(int status, Duration delay) {
        nextAnswers.add(new Answer(status, delay));
    }

    /** The status of each later answer, for example {@code 500} to make the sender try again. */
    public void answerWith(int status) {
        answerStatus = status;
    }

    /** The wait before each later answer, to make the sender reach its reply timeout. */
    public void answerAfter(Duration delay) {
        answerDelay = delay;
    }

    /** The oldest delivery that no test has read. It waits until one arrives, and fails after the limit. */
    public Delivery next(Duration limit) throws InterruptedException {
        Delivery delivery = deliveries.poll(limit.toMillis(), TimeUnit.MILLISECONDS);
        if (delivery == null) {
            throw new AssertionError("No webhook arrived in " + limit);
        }
        return delivery;
    }

    /**
     * The deliveries so far with this text in the body, for example the label of a test. It does not wait, and it leaves
     * them for {@link #next}.
     */
    public List<Delivery> deliveriesWith(String text) {
        return deliveries.stream()
                .filter(delivery -> delivery.body().contains(text))
                .toList();
    }

    private void receive(HttpExchange exchange) throws IOException {
        try (exchange) {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Delivery delivery = new Delivery(
                    body,
                    header(exchange, "Stripe-Signature"),
                    header(exchange, "Content-Type"),
                    header(exchange, "User-Agent"));
            // Read it before "add": after it, the test can set the answer of the next request.
            Answer next = nextAnswers.poll();
            Answer answer = next != null ? next : new Answer(answerStatus, answerDelay);
            deliveries.add(delivery);
            waitFor(answer.delay());
            if (answer.status() / 100 == 3) {
                // A sender that follows redirects comes back here and gets the next answer.
                exchange.getResponseHeaders().add("Location", url().toString());
            }
            // -1: the answer has no body.
            exchange.sendResponseHeaders(answer.status(), -1);
        }
    }

    private static String header(HttpExchange exchange, String name) {
        return Objects.requireNonNullElse(exchange.getRequestHeaders().getFirst(name), "");
    }

    private static void waitFor(Duration delay) throws InterruptedIOException {
        try {
            Thread.sleep(delay);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("The receiver closed during a late answer.");
        }
    }

    @Override
    public void close() {
        server.stop(0);
        // Interrupts the late answers, so that "close" does not wait for them.
        threads.shutdownNow();
    }
}
