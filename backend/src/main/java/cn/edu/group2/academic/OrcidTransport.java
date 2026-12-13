package cn.edu.group2.academic;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import org.springframework.stereotype.Component;

@Component
class OrcidTransport {
    String exchange(String endpoint,String form) throws IOException,InterruptedException {
        var post=HttpRequest.newBuilder(URI.create(endpoint+"/oauth/token")).timeout(Duration.ofSeconds(10))
            .header("Content-Type","application/x-www-form-urlencoded").header("Accept","application/json")
            .POST(HttpRequest.BodyPublishers.ofString(form)).build();
        try (var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            var response=client.send(post,HttpResponse.BodyHandlers.ofString());
            if (response.statusCode()!=200) throw new IOException("ORCID token request failed");
            return response.body();
        }
    }
}
