package cn.edu.group2.academic;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Collections;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/trends")
class TrendController {
    private final TrendService trends;
    private final String trustedProxy;

    TrendController(TrendService trends, @Value("${APP_TRENDS_TRUSTED_PROXY:}") String trustedProxy) {
        this.trends = trends;
        this.trustedProxy = trustedProxy.strip();
    }

    record Search(String term, String dataset) {}
    record Download(String workId) {}

    @GetMapping
    Object ranking(@RequestParam(defaultValue="real") String dataset, @RequestParam(defaultValue="7") int days) {
        return trends.ranking(dataset, days);
    }

    @PostMapping("/search")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void search(@RequestBody Search input, HttpServletRequest request) {
        trends.search(input.term(), input.dataset(), client(request));
    }

    @PostMapping("/download")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void download(@RequestBody Download input, HttpServletRequest request) {
        trends.download(input.workId(), client(request));
    }

    // The deployment gateway overwrites X-Forwarded-For with one literal address.
    // A direct caller, forwarded list, malformed value or unavailable gateway cannot assert an identity.
    String client(HttpServletRequest request) {
        String peer = request.getRemoteAddr();
        if (trustedProxy.isEmpty()) return peer;
        var headers = Collections.list(request.getHeaders("X-Forwarded-For"));
        if (headers.size() != 1) return peer;
        String value = headers.getFirst().strip();
        if (value.length() > 45 || !(value.matches("(?:\\d{1,3}\\.){3}\\d{1,3}")
            || (value.contains(":") && value.matches("[0-9A-Fa-f:.]+")))) return peer;
        try {
            for (var proxy : InetAddress.getAllByName(trustedProxy)) {
                if (proxy.equals(InetAddress.getByName(peer))) return InetAddress.getByName(value).getHostAddress();
            }
        } catch (UnknownHostException ignored) {
            // Fail closed to the direct peer.
        }
        return peer;
    }
}
