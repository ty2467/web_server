package com.example.demo;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.text.Normalizer;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Anonymous comments for article_display rows.
 *
 *   GET  /api/articles/{slug}/comments?before={id}&limit={n}   newest first, keyset paged
 *   POST /api/articles/{slug}/comments   { "body": "..." }
 *
 * Accepted text: Han + Latin letters, decimal digits, punctuation (ASCII,
 * CJK and full-width), math/currency symbols, ^ `, ASCII space, ideographic
 * space, newline. Must contain at least one Han or Latin letter. Mirrored
 * client-side in comment.model.ts.
 */
@RestController
@RequestMapping("/api/articles/{slug}/comments")
class ArticleCommentController {

    static final int MAX_CODE_POINTS = 1000;
    private static final int DEFAULT_PAGE = 20;
    private static final int MAX_PAGE = 50;

    private static final int MIN_GAP_SECONDS = 30;   // per IP, across all articles
    private static final int MAX_PER_HOUR = 20;      // per IP, across all articles

    private static final Pattern ALLOWED = Pattern.compile(
            "[\\p{IsHan}\\p{IsLatin}\\p{Nd}\\p{P}\\p{Sm}\\p{Sc}^`\\x20\\u3000\\n]+");
    private static final Pattern HAS_LETTER = Pattern.compile("[\\p{IsHan}\\p{IsLatin}]");

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbcTemplate;

    @Value("${app.editorial-zone}")
    private String editorialZoneId;

    @Value("${app.comment-ip-salt}")
    private String ipSalt;

    ArticleCommentController(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @GetMapping
    public ResponseEntity<CommentPageDTO> list(@PathVariable String slug,
                                               @RequestParam(required = false) Long before,
                                               @RequestParam(defaultValue = "" + DEFAULT_PAGE) int limit) {
        Long editorsDbId = resolvePublished(slug);
        if (editorsDbId == null) return ResponseEntity.notFound().build();

        int n = Math.max(1, Math.min(limit, MAX_PAGE));
        long cursor = before == null ? Long.MAX_VALUE : before;

        // limit + 1 to learn hasMore without a second query
        List<CommentDTO> rows = jdbcTemplate.query(
                "SELECT id, body, created_at FROM article_comment " +
                        "WHERE editors_db_id = ? AND state = 'visible' AND id < ? " +
                        "ORDER BY id DESC LIMIT ?",
                (rs, i) -> {
                    CommentDTO c = new CommentDTO();
                    c.id = rs.getLong("id");
                    c.body = rs.getString("body");
                    c.createdAt = toIso(rs.getTimestamp("created_at"));
                    return c;
                },
                editorsDbId, cursor, n + 1
        );

        CommentPageDTO page = new CommentPageDTO();
        page.hasMore = rows.size() > n;
        page.comments = page.hasMore ? rows.subList(0, n) : rows;
        Integer total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM article_comment WHERE editors_db_id = ? AND state = 'visible'",
                Integer.class, editorsDbId);
        page.total = total == null ? 0 : total;
        return ResponseEntity.ok(page);
    }

    @PostMapping
    public ResponseEntity<?> create(@PathVariable String slug,
                                    @RequestBody CommentRequest req,
                                    HttpServletRequest http) {
        Long editorsDbId = resolvePublished(slug);
        if (editorsDbId == null) return ResponseEntity.notFound().build();

        String body = normalize(req == null ? null : req.body);
        if (body.isEmpty()) return bad("empty");
        if (body.codePointCount(0, body.length()) > MAX_CODE_POINTS) return bad("length");
        if (!ALLOWED.matcher(body).matches() || !HAS_LETTER.matcher(body).find()) return bad("chars");

        byte[] ipHash = hashIp(http.getRemoteAddr());
        LocalDateTime now = LocalDateTime.now(ZoneId.of(editorialZoneId));

        Map<String, Object> recent = jdbcTemplate.queryForMap(
                "SELECT COUNT(*) AS hour_n, COALESCE(SUM(created_at > ?), 0) AS gap_n " +
                        "FROM article_comment WHERE ip_hash = ? AND created_at > ?",
                Timestamp.valueOf(now.minusSeconds(MIN_GAP_SECONDS)),
                ipHash,
                Timestamp.valueOf(now.minusHours(1))
        );
        long gapN = ((Number) recent.get("gap_n")).longValue();
        long hourN = ((Number) recent.get("hour_n")).longValue();
        if (gapN > 0 || hourN >= MAX_PER_HOUR) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("error", "rate"));
        }

        byte[] tokenBytes = new byte[32];
        RANDOM.nextBytes(tokenBytes);
        String deleteToken = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);
        byte[] tokenHash = sha256(deleteToken);

        Timestamp createdAt = Timestamp.valueOf(now);
        KeyHolder keys = new GeneratedKeyHolder();
        jdbcTemplate.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO article_comment (editors_db_id, body, ip_hash, delete_token_hash, created_at) " +
                            "VALUES (?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, editorsDbId);
            ps.setString(2, body);
            ps.setBytes(3, ipHash);
            ps.setBytes(4, tokenHash);
            ps.setTimestamp(5, createdAt);
            return ps;
        }, keys);

        CommentDTO c = new CommentDTO();
        c.id = keys.getKey().longValue();
        c.body = body;
        c.createdAt = toIso(createdAt);
        c.deleteToken = deleteToken; // only ever sent here, once
        return ResponseEntity.status(HttpStatus.CREATED).body(c);
    }

    /** Hard delete by the poster. Wrong token and nonexistent id both → 404. */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable String slug,
                                       @PathVariable long id,
                                       @RequestHeader(value = "X-Delete-Token", required = false) String token) {
        if (token == null || token.isEmpty()) return ResponseEntity.notFound().build();
        int deleted = jdbcTemplate.update(
                "DELETE FROM article_comment " +
                        "WHERE id = ? AND delete_token_hash = ? " +
                        "AND editors_db_id = (SELECT editors_db_id FROM article_display WHERE slug = ?)",
                id, sha256(token), slug);
        return deleted == 0 ? ResponseEntity.notFound().build() : ResponseEntity.noContent().build();
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Long resolvePublished(String slug) {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT editors_db_id FROM article_display WHERE slug = ? AND state = 'published'",
                Long.class, slug);
        return ids.isEmpty() ? null : ids.get(0);
    }

    /** NFC, CRLF/CR → LF, tab → space, trim, cap blank-line runs at one. */
    static String normalize(String raw) {
        if (raw == null) return "";
        String s = Normalizer.normalize(raw, Normalizer.Form.NFC)
                .replaceAll("\\r\\n?", "\n")
                .replace('\t', ' ')
                .strip();
        return s.replaceAll("\\n{3,}", "\n\n");
    }

    private byte[] hashIp(String ip) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(ipSalt.getBytes(StandardCharsets.UTF_8));
            md.update(ip.getBytes(StandardCharsets.UTF_8));
            return md.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ResponseEntity<Map<String, String>> bad(String code) {
        return ResponseEntity.badRequest().body(Map.of("error", code));
    }

    private String toIso(Timestamp ts) {
        if (ts == null) return null;
        return ts.toLocalDateTime()
                .atZone(ZoneId.of(editorialZoneId))
                .toOffsetDateTime()
                .toString();
    }
}

/** Matches ArticleComment in comment.model.ts. */
class CommentDTO {
    public long id;
    public String body;
    public String createdAt;
    /** Set only on the POST response; omitted from list output. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public String deleteToken;
}

/** Matches CommentPage in comment.model.ts. */
class CommentPageDTO {
    public List<CommentDTO> comments;
    public boolean hasMore;
    public int total;
}

class CommentRequest {
    public String body;
}