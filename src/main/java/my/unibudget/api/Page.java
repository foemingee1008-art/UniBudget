package my.unibudget.api;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import my.unibudget.common.ApiException;

/**
 * Collection page (contract v0.1 §02): {@code {"items": [...], "nextCursor": "..." | null}}.
 * {@code limit} defaults to 50, max 200. Cursors are opaque; pass {@code nextCursor} back unchanged.
 */
public record Page<T>(List<T> items, String nextCursor) {

    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 200;

    /** Parsed paging request: rows to skip and page size. */
    public record Request(int offset, int limit) {
    }

    public static Request request(String cursor, Integer limit) {
        int size = limit == null ? DEFAULT_LIMIT : limit;
        if (size < 1 || size > MAX_LIMIT) {
            throw ApiException.unprocessable("INVALID_LIMIT", "limit must be between 1 and " + MAX_LIMIT + ".");
        }
        int offset = 0;
        if (cursor != null && !cursor.isBlank()) {
            try {
                String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
                if (!raw.startsWith("o:")) {
                    throw new IllegalArgumentException();
                }
                offset = Integer.parseInt(raw.substring(2));
                if (offset < 0) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException e) {
                throw ApiException.badRequest("INVALID_CURSOR", "The cursor is not valid. Start again without it.");
            }
        }
        return new Request(offset, size);
    }

    /** Builds a page from {@code limit + 1} fetched rows. */
    public static <T> Page<T> of(List<T> fetched, Request req) {
        if (fetched.size() > req.limit()) {
            String next = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(("o:" + (req.offset() + req.limit())).getBytes(StandardCharsets.UTF_8));
            return new Page<>(fetched.subList(0, req.limit()), next);
        }
        return new Page<>(fetched, null);
    }
}
