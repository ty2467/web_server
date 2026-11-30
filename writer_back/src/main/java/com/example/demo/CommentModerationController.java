package org.example.springboottutorial;

import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * CMS-side moderation of reader comments (article_comment in phoenix_web).
 * Keyed by editors_db_id, which is the dashboard's article id. Behind the
 * same form login as everything else in writer_back.
 *
 *   GET    /api/articles/{id}/comments?state=all|visible|hidden&ip=&before=&limit=
 *   PATCH  /api/comments   { "ids": [..], "state": "visible" | "hidden" }
 *   DELETE /api/comments   [..ids]
 *
 * Hidden comments drop out of the reader's list and count immediately
 * (reader_back filters state = 'visible', and nginx doesn't cache comments).
 */
@RestController
class CommentModerationController {

    private static final Set<String> STATES = Set.of("visible", "hidden");
    private static final Pattern IP_HEX = Pattern.compile("[0-9a-f]{64}");
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_PAGE = 200;

    private final JdbcTemplate jdbcTemplate;

    CommentModerationController(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @GetMapping("/api/articles/{id}/comments")
    public ResponseEntity<?> list(@PathVariable long id,
                                  @RequestParam(defaultValue = "all") String state,
                                  @RequestParam(required = false) String ip,
                                  @RequestParam(required = false) Long before,
                                  @RequestParam(defaultValue = "50") int limit) {
        if (!state.equals("all") && !STATES.contains(state)) {
            return ResponseEntity.badRequest().body(Map.of("error", "Unknown state"));
        }
        if (ip != null && !IP_HEX.matcher(ip).matches()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad ip hash"));
        }
        int n = Math.max(1, Math.min(limit, MAX_PAGE));

        StringBuilder sql = new StringBuilder(
                "SELECT id, body, state, ip_hash, created_at FROM article_comment WHERE editors_db_id = ? AND id < ?");
        List<Object> args = new ArrayList<>(List.of(id, before == null ? Long.MAX_VALUE : before));
        if (!state.equals("all")) { sql.append(" AND state = ?"); args.add(state); }
        if (ip != null)           { sql.append(" AND ip_hash = UNHEX(?)"); args.add(ip); }
        sql.append(" ORDER BY id DESC LIMIT ?");
        args.add(n + 1);

        List<CommentAdminDTO> rows = jdbcTemplate.query(sql.toString(), (rs, i) -> {
            CommentAdminDTO c = new CommentAdminDTO();
            c.id = rs.getLong("id");
            c.body = rs.getString("body");
            c.state = rs.getString("state");
            c.ipHash = HexFormat.of().formatHex(rs.getBytes("ip_hash"));
            c.createdAt = rs.getTimestamp("created_at").toLocalDateTime().format(TS);
            return c;
        }, args.toArray());

        CommentAdminPage page = new CommentAdminPage();
        page.hasMore = rows.size() > n;
        page.comments = page.hasMore ? rows.subList(0, n) : rows;

        // Counts for the filter tabs — always per article, ignoring the active filter.
        jdbcTemplate.query(
                "SELECT state, COUNT(*) AS n FROM article_comment WHERE editors_db_id = ? GROUP BY state",
                rs -> {
                    if ("visible".equals(rs.getString("state"))) page.visible = rs.getInt("n");
                    else page.hidden = rs.getInt("n");
                }, id);

        return ResponseEntity.ok(page);
    }

    @PatchMapping("/api/comments")
    public ResponseEntity<?> setState(@RequestBody CommentStateRequest req) {
        if (req == null || req.ids == null || req.ids.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "No IDs provided"));
        }
        if (!STATES.contains(req.state)) {
            return ResponseEntity.badRequest().body(Map.of("error", "Unknown state"));
        }
        List<Object> args = new ArrayList<>();
        args.add(req.state);
        args.addAll(req.ids);
        int updated = jdbcTemplate.update(
                "UPDATE article_comment SET state = ? WHERE id IN (" + placeholders(req.ids.size()) + ")",
                args.toArray());
        return ResponseEntity.ok(Map.of("count", updated));
    }

    @DeleteMapping("/api/comments")
    public ResponseEntity<?> delete(@RequestBody List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "No IDs provided"));
        }
        int deleted = jdbcTemplate.update(
                "DELETE FROM article_comment WHERE id IN (" + placeholders(ids.size()) + ")",
                ids.toArray());
        return ResponseEntity.ok(Map.of("count", deleted));
    }

    private static String placeholders(int n) {
        return String.join(",", java.util.Collections.nCopies(n, "?"));
    }
}

class CommentAdminDTO {
    public long id;
    public String body;
    public String state;
    /** Hex SHA-256(salt || ip) — same value for the same source, never the IP. */
    public String ipHash;
    /** Editorial-zone wall time, as stored. */
    public String createdAt;
}

class CommentAdminPage {
    public List<CommentAdminDTO> comments;
    public boolean hasMore;
    public int visible;
    public int hidden;
}

class CommentStateRequest {
    public List<Long> ids;
    public String state;
}