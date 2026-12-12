package cn.edu.group2.academic;

import java.net.URI;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class WebPortalController {
    @GetMapping("/")
    public ResponseEntity<Void> home(HttpServletRequest request) {
        String query = request.getQueryString();
        return ResponseEntity.status(HttpStatus.FOUND)
            .location(URI.create("/api/web/" + (query == null ? "" : "?" + query))).build();
    }

    @GetMapping({"/api/web", "/api/web/"})
    public ResponseEntity<Void> index(HttpServletRequest request) {
        String query = request.getQueryString();
        URI page = URI.create("/api/web/index.html" + (query == null ? "" : "?" + query));
        return ResponseEntity.status(HttpStatus.FOUND).location(page).build();
    }
}
