package net.iotku.subdonic.ApiClient;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

public class Http {
    private static final HttpClient httpClient = HttpClient.newHttpClient();
    public static final ObjectMapper MAPPER = new ObjectMapper();

    public static HttpResponse<String> makeGetRequest(String url) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder().uri(URI.create(url)).GET().build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    }
}
