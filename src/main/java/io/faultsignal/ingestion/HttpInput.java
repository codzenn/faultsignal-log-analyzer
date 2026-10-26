package io.faultsignal.ingestion;

import java.io.FilterReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

public final class HttpInput {
    private HttpInput() { }

    public static Reader open(URI uri) throws IOException {
        if (uri.getScheme() == null || !java.util.Set.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("--url requires an HTTP(S) URL without credentials or fragment");
        }
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        try {
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30))
                    .header("Accept", "text/plain, application/x-ndjson").GET().build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) {
                response.body().close();
                client.close();
                throw new IOException("Log endpoint returned HTTP " + response.statusCode());
            }
            return new FilterReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8)) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        client.close();
                    }
                }
            };
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            client.close();
            throw new IOException("HTTP log request interrupted", ex);
        } catch (IOException | IllegalArgumentException ex) {
            client.close();
            throw ex;
        }
    }
}
