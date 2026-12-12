package cn.edu.group2.academic;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/me/library")
public class LibraryController {
    private final AuthService auth;
    private final LibraryService library;

    LibraryController(AuthService auth, LibraryService library) {
        this.auth = auth;
        this.library = library;
    }

    record Favorite(@NotBlank @Size(max=36) String workId, @Size(max=80) String folder, @Size(max=500) String tags) {}
    record Reading(@NotBlank @Size(max=36) String workId, @Min(0) @Max(100) Integer progress) {}
    record Selection(@NotEmpty @Size(max=100) List<@NotBlank @Size(max=36) String> workIds) {}
    record Removal(@NotBlank String section, @NotBlank @Size(max=64) String key) {}
    record History(@NotBlank String section) {}
    record Folder(@NotBlank @Size(max=80) String from, @NotNull @Size(max=80) String to) {}

    @GetMapping
    Object list(HttpServletRequest request, @RequestParam(defaultValue="favorites") String section,
                @RequestParam(defaultValue="0") int page, @RequestParam(required=false) String folder,
                @RequestParam(defaultValue="") String tag) {
        return library.list(auth.require(request).id(), section, page, folder, tag);
    }

    @PostMapping("/selection")
    Object selection(HttpServletRequest request, @Valid @RequestBody Selection body) {
        return library.selection(auth.require(request).id(), body.workIds());
    }

    @PostMapping("/favorite")
    Object favorite(HttpServletRequest request, @Valid @RequestBody Favorite body) {
        return library.favorite(auth.require(request).id(), body.workId(), body.folder(), body.tags());
    }

    @PostMapping("/folder")
    Object folder(HttpServletRequest request, @Valid @RequestBody Folder body) {
        return library.moveFolder(auth.require(request).id(), body.from(), body.to());
    }

    @PostMapping("/reading")
    Object reading(HttpServletRequest request, @Valid @RequestBody Reading body) {
        return library.reading(auth.require(request).id(), body.workId(), body.progress());
    }

    @PostMapping("/search")
    Object search(HttpServletRequest request, @RequestBody Map<String,List<String>> filters) {
        return library.search(auth.require(request).id(), filters);
    }

    @PostMapping("/remove")
    Object remove(HttpServletRequest request, @Valid @RequestBody Removal body) {
        return library.remove(auth.require(request).id(), body.section(), body.key());
    }

    @PostMapping("/clear")
    Object clear(HttpServletRequest request, @Valid @RequestBody History body) {
        return library.clear(auth.require(request).id(), body.section());
    }
}
