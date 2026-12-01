package com.example.demo;

import com.fasterxml.jackson.annotation.JsonRawValue;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.sql.Timestamp;
import java.time.ZoneId;
import java.util.List;

/**
 * Serves article.model.ts's Article shape straight from article_display —
 * the read model kept in sync from editors_db by the standalone RabbitMQ
 * consumer (consumer_editorsdb), not by anything in this project.
 *
 * Replaces the old /api/articles/{id} path (ArticleDTO/ArticlePageDTO/
 * queryArticleDTOs, reading article_paragraphs + article_media). Those
 * child tables and that DTO chain are gone from this endpoint — everything
 * an article needs is one row plus one JSON column now.
 */
@RestController
@RequestMapping("/api")
class ArticleDetailController {

    private final JdbcTemplate jdbcTemplate;
    @Value("${app.base-url}")
    private String baseUrl;

    @Value("${app.editorial-zone}")
    private String editorialZoneId;

    ArticleDetailController(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Called by the route resolver before GET /articles/{slug}, so the
     *  returned view_count already includes this visit. Single atomic
     *  UPDATE, no read-modify-write race between concurrent viewers. */
    @PostMapping("/articles/{slug}/view")
    public ResponseEntity<Void> recordView(@PathVariable String slug) {
        int updated = jdbcTemplate.update(
                "UPDATE article_display SET view_count = view_count + 1 " +
                        "WHERE slug = ? AND state = 'published'",
                slug
        );
        return updated == 0 ? ResponseEntity.notFound().build() : ResponseEntity.noContent().build();
    }

    /** Heart click. Same atomic increment as recordView; the client already
     *  shows +1 optimistically, so nothing to return. */
    @PostMapping("/articles/{slug}/like")
    public ResponseEntity<Void> recordLike(@PathVariable String slug) {
        int updated = jdbcTemplate.update(
                "UPDATE article_display SET like_count = like_count + 1 " +
                        "WHERE slug = ? AND state = 'published'",
                slug
        );
        return updated == 0 ? ResponseEntity.notFound().build() : ResponseEntity.noContent().build();
    }

    @GetMapping("/articles/{slug}")
    public ResponseEntity<ArticleDetailDTO> getArticle(@PathVariable String slug) {
        System.out.println("any activation");
        List<ArticleDetailDTO> rows = jdbcTemplate.query(
                "SELECT * FROM article_display WHERE slug = ? AND state = 'published'",
                (rs, rowNum) -> {
                    ArticleDetailDTO dto = new ArticleDetailDTO();
                    dto.schema = rs.getInt("schema_version");
                    dto.id = rs.getLong("id");
                    dto.slug = rs.getString("slug");
                    dto.canonicalUrl = baseUrl + "/article/" + dto.slug;
                    dto.headline = rs.getString("headline");
                    dto.dek = rs.getString("dek");
                    dto.category = rs.getString("category");
                    dto.author = rs.getString("author_name");
                    dto.publishedAt = toIso(rs.getTimestamp("published_at"));
                    dto.updatedAt = toIso(rs.getTimestamp("revised_at")); // null-safe, stays null if never revised
                    dto.state = rs.getString("state");
                    dto.readingTimeMinutes = rs.getInt("reading_time_minutes");
                    dto.blocks = rs.getString("content_blocks"); // already display-shape JSON, embedded raw
                    dto.viewCount = rs.getInt("view_count");
                    dto.likeCount = rs.getInt("like_count");
                    System.out.println("basic construction terminal point reached");
                    String leadUrl = rs.getString("lead_image_url");
                    if (leadUrl != null) {
                        LeadImageDTO lead = new LeadImageDTO();
                        lead.url = leadUrl;
                        lead.alt = rs.getString("lead_image_alt");
                        lead.caption = rs.getString("lead_image_caption");
                        lead.credit = rs.getString("lead_image_credit");
                        dto.leadImage = lead;

                    }
                    return dto;
                }, slug
        );

        return rows.isEmpty() ? ResponseEntity.notFound().build() : ResponseEntity.ok(rows.get(0));
    }

    /** Matches Pick<Article, 'slug' | 'headline'> on the frontend — nothing more. */
    @GetMapping("/articles/{slug}/suggested")
    public List<SuggestedArticleDTO> getSuggested(@PathVariable String slug) {
        return jdbcTemplate.query(
                """
                SELECT h.slug, h.title AS headline
                FROM home_page src
                JOIN home_page h
                  ON h.slug <> src.slug
                 AND h.embedding <> REPEAT(X'0000803f', 768)
                WHERE src.slug = ?
                  AND src.embedding <> REPEAT(X'0000803f', 768)
                ORDER BY VEC_DISTANCE_COSINE(h.embedding, src.embedding)
                LIMIT 4
                """,
                (rs, rowNum) -> {
                    SuggestedArticleDTO s = new SuggestedArticleDTO();
                    s.slug = rs.getString("slug");
                    s.headline = rs.getString("headline");
                    return s;
                }, slug
        );
    }

    private String toIso(Timestamp ts) {
        if (ts == null) return null;
        return ts.toLocalDateTime()
                .atZone(ZoneId.of(editorialZoneId))
                .toOffsetDateTime()
                .toString();
    }
}

/** Field-for-field match with Article in article.model.ts. */
class ArticleDetailDTO {
    public int schema;
    public long id;
    public String slug;
    public String canonicalUrl;
    public String headline;
    public String dek;
    public String category;
    public String author;
    public String publishedAt;
    public String updatedAt;
    public LeadImageDTO leadImage;
    @JsonRawValue
    public String blocks; // raw content_blocks JSON, embedded as-is — not re-parsed
    public String state;


    public int readingTimeMinutes;
    public int viewCount;
    public int likeCount;

}

class LeadImageDTO {
    public String url;
    public String alt;
    public String caption;
    public String credit;
}

class SuggestedArticleDTO {
    public String slug;
    public String headline;
}