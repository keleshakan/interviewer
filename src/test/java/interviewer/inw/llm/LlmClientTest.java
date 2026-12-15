package interviewer.inw.llm;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Runs {@link LlmClient} against a fake LM Studio server. */
class LlmClientTest {

    private static final String OK = """
            {"choices": [{"finish_reason": "stop", "message": {"content": "{\\"answer\\": 42}"}}]}""";
    private static final String CONTEXT_EXCEEDED = """
            {"error": "Engine protocol predict stream returned an error: {\\"code\\":500,\\"message\\":\\"Context \
            size has been exceeded.\\",\\"type\\":\\"server_error\\"}"}""";
    private static final LlmClient.Prompt PROMPT =
            new LlmClient.Prompt("system", "user", "test", Map.of("type", "object"), 100, 0.0);

    private final AtomicInteger requests = new AtomicInteger();
    private final List<Response> responses = new ArrayList<>();
    // Several server threads, so the server itself would allow parallel requests like LM Studio does.
    private final ExecutorService serverThreads = Executors.newFixedThreadPool(4);
    private HttpServer server;
    /** The body of GET /v1/models. */
    private String models = "{\"data\": []}";

    private record Response(int status, String body) {
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
        serverThreads.shutdownNow();
    }

    @Test
    void retriesOnceWhenAnotherProgramFilledTheContext() {
        LlmClient client = clientFor(new Response(400, CONTEXT_EXCEEDED), new Response(200, OK));

        assertThat(client.chatJson(PROMPT)).isEqualTo("{\"answer\": 42}");
        assertThat(requests).hasValue(2);
    }

    @Test
    void explainsAContextOverflowThatHappensTwice() {
        LlmClient client = clientFor(new Response(400, CONTEXT_EXCEEDED), new Response(400, CONTEXT_EXCEEDED));

        assertThatThrownBy(() -> client.chatJson(PROMPT))
                .isInstanceOf(LlmException.class)
                .hasMessageContaining("ran out of context")
                .hasMessageNotContaining("HTTP 400");
        assertThat(requests).hasValue(2);
    }

    @Test
    void doesNotRetryOtherErrors() {
        LlmClient client = clientFor(new Response(400, "{\"error\": \"model not loaded\"}"), new Response(200, OK));

        assertThatThrownBy(() -> client.chatJson(PROMPT))
                .isInstanceOf(LlmException.class)
                .hasMessageContaining("HTTP 400");
        assertThat(requests).hasValue(1);
    }

    @Test
    void sendsOneRequestAtATime() throws Exception {
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maxRunning = new AtomicInteger();
        LlmClient client = startServer(exchange -> {
            maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
            try {
                Thread.sleep(150);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            running.decrementAndGet();
            respond(exchange, new Response(200, OK));
        });

        try (ExecutorService callers = Executors.newFixedThreadPool(3)) {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                results.add(callers.submit(() -> client.chatJson(PROMPT)));
            }
            for (Future<String> result : results) {
                assertThat(result.get()).isEqualTo("{\"answer\": 42}");
            }
        }
        assertThat(maxRunning).hasValue(1);
    }

    @Test
    void theModelCheckPassesWhenTheModelIsListed() {
        models = "{\"object\": \"list\", \"data\": [{\"id\": \"other-model\"}, {\"id\": \"test-model\"}]}";
        LlmClient client = clientFor();

        client.checkAvailable();

        assertThat(requests).as("no chat request").hasValue(0);
    }

    @Test
    void theModelCheckNamesAMissingModel() {
        models = "{\"object\": \"list\", \"data\": [{\"id\": \"other-model\"}]}";
        LlmClient client = clientFor();

        assertThatThrownBy(client::checkAvailable)
                .isInstanceOf(LlmException.class)
                .hasMessage("LM Studio is running but the model 'test-model' is not available. Load it and try again.");
    }

    @Test
    void theModelCheckExplainsThatLmStudioIsNotRunning() {
        LlmClient client = clientFor();
        String baseUrl = "http://localhost:" + server.getAddress().getPort() + "/v1";
        server.stop(0);
        server = null;

        assertThatThrownBy(client::checkAvailable)
                .isInstanceOf(LlmException.class)
                .hasMessage("Cannot reach LM Studio at " + baseUrl + ". Start its local server and load the model "
                        + "'test-model'.");
    }

    @Test
    void theModelCheckDoesNotWaitForARunningChat() throws Exception {
        models = "{\"data\": [{\"id\": \"test-model\"}]}";
        CountDownLatch chatArrived = new CountDownLatch(1);
        CountDownLatch finishChat = new CountDownLatch(1);
        LlmClient client = startServer(exchange -> {
            chatArrived.countDown();
            try {
                finishChat.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, new Response(200, OK));
        });

        try (ExecutorService caller = Executors.newSingleThreadExecutor()) {
            Future<String> chat = caller.submit(() -> client.chatJson(PROMPT));
            assertThat(chatArrived.await(5, TimeUnit.SECONDS)).isTrue();

            long started = System.nanoTime();
            client.checkAvailable();
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));

            finishChat.countDown();
            assertThat(chat.get(5, TimeUnit.SECONDS)).isEqualTo("{\"answer\": 42}");
        }
    }

    /** A client for a server that gives these responses in order. */
    private LlmClient clientFor(Response... answers) {
        responses.addAll(List.of(answers));
        return startServer(exchange -> respond(exchange, responses.get(requests.get() - 1)));
    }

    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private LlmClient startServer(Handler handler) {
        try {
            server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(serverThreads);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            requests.incrementAndGet();
            handler.handle(exchange);
        });
        server.createContext("/v1/models", exchange -> respond(exchange, new Response(200, models)));
        server.start();
        return new LlmClient("http://localhost:" + server.getAddress().getPort() + "/v1", "test-model", "key");
    }

    private static void respond(HttpExchange exchange, Response response) throws IOException {
        byte[] body = response.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(response.status(), body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }
}
