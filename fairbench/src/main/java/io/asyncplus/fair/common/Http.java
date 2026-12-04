package io.asyncplus.fair.common;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;

/** One shared HTTP client for every style, so connection handling is identical. */
public final class Http {
    public static final HttpClient CLIENT = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .executor(Executors.newVirtualThreadPerTaskExecutor())
            .build();

    private Http() {
    }

    /** Thrown for a non-200 answer. */
    public static final class HttpError extends IOException {
        public final int status;

        public HttpError(int status) {
            super("HTTP " + status);
            this.status = status;
        }
    }

    /** Blocking GET returning the body; throws {@link HttpError} on a non-200 status. */
    public static String get(URI uri) throws IOException, InterruptedException {
        HttpResponse<String> r = CLIENT.send(HttpRequest.newBuilder(uri).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            throw new HttpError(r.statusCode());
        }
        return r.body();
    }

    /**
     * Non-blocking GET for the CompletableFuture style. Cancelling (or failing) the
     * returned future cancels the underlying exchange.
     */
    public static CompletableFuture<String> getAsync(URI uri) {
        CompletableFuture<HttpResponse<String>> raw = CLIENT.sendAsync(HttpRequest.newBuilder(uri).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        CompletableFuture<String> out = new CompletableFuture<>();
        raw.whenComplete((r, e) -> {
            if (e != null) {
                out.completeExceptionally(e);
            } else if (r.statusCode() != 200) {
                out.completeExceptionally(new HttpError(r.statusCode()));
            } else {
                out.complete(r.body());
            }
        });
        out.whenComplete((v, e) -> {
            if (e != null) {
                raw.cancel(true);
            }
        });
        return out;
    }
}
