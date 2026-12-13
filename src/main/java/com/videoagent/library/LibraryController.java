package com.videoagent.library;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class LibraryController {

    private final LibraryService library;
    private final LibrarySearch search;
    private final ChunkStore store;

    public LibraryController(LibraryService library, LibrarySearch search, ChunkStore store) {
        this.library = library;
        this.search = search;
        this.store = store;
    }

    @GetMapping("/api/library")
    public List<LibraryIndex> list() {
        return library.list();
    }

    @PostMapping("/api/videos/{videoId}/library")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public LibraryIndex add(@PathVariable Long videoId) {
        return library.add(videoId);
    }

    @DeleteMapping("/api/videos/{videoId}/library")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable Long videoId) {
        library.remove(videoId);
    }

    @GetMapping("/api/videos/{videoId}/library/chunks")
    public List<ChunkStore.Row> chunks(@PathVariable Long videoId) {
        return store.byVideo(videoId);
    }

    @GetMapping("/api/library/search")
    public List<ChunkStore.Row> search(@RequestParam String q, @RequestParam(defaultValue = "HYBRID") LibrarySearch.Mode mode,
                                       @RequestParam(defaultValue = "10") int limit) {
        if (q.isBlank() || q.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "q must have 1 to 200 characters");
        }
        return search.search(q.strip(), mode, Math.clamp(limit, 1, 20));
    }
}
