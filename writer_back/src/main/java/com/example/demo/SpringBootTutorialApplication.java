package org.example.springboottutorial;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;

import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import java.io.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.http.ResponseEntity;

// Java NIO for modern file path and filesystem operations
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

// Java IO for streaming and assembling the 15GB file
import java.io.OutputStream;
import java.io.BufferedOutputStream;

import java.util.concurrent.locks.ReentrantLock;
import org.springframework.dao.DuplicateKeyException;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import static org.springframework.security.config.Customizer.withDefaults;

import org.springframework.context.annotation.Bean;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;


/* foreign key handler*/
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;

// Jackson 3 — the version Spring Boot 4 ships and auto-configures. Used for
// the content_blocks JSON column round-trip (Java <-> JSON string at the
// JDBC boundary). Same mapper Spring uses for HTTP, injected rather than
// hand-built, so there's exactly one Jackson on the classpath.
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.core.type.TypeReference;

@SpringBootApplication
@RestController
@CrossOrigin(origins = "*")
/**
 * editors_db is the write model for this CMS (one row per article,
 * content_blocks holds the full block array — every paragraph's Tiptap
 * JSON, every image/video url, caption, and alignment, in the order the
 * editor arranged them). It's intentionally separate from news_articles
 * and its child tables, which are the read model serving the public site.
 * Nothing here writes to news_articles; that's a different pipeline's job.
 */

public class SpringBootTutorialApplication {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    // Spring Boot 4 auto-configures a JsonMapper (Jackson 3) — inject it
    // rather than building one, so HTTP and DB serialization share exactly
    // one configured mapper.
    @Autowired
    private JsonMapper jsonMapper;


    @Autowired
    private EditorsDbEventPublisher eventPublisher;

    @Autowired
    private TitleEmbedder titleEmbedder;


    // <input type="datetime-local"> sends/expects exactly "yyyy-MM-ddTHH:mm"
    // (seconds optional) — Java's default ISO_LOCAL_DATE_TIME parser matches
    // that format already, no custom pattern needed for parsing. Formatting
    // back out on read still needs an explicit pattern, since
    // Timestamp.toString() produces "yyyy-MM-dd HH:mm:ss.S" (space-
    // separated, fractional seconds) — not what the input element accepts.
    private static final DateTimeFormatter DATETIME_LOCAL_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");

    private Timestamp parseDateTimeLocal(String raw) {
        return Timestamp.valueOf(LocalDateTime.parse(raw));
    }

    private String formatDateTimeLocal(Timestamp ts) {
        return ts.toLocalDateTime().format(DATETIME_LOCAL_FORMAT);
    }


    @Value("${img_vid_root}")
    private String WEB_ROOT;


//    private String targetSubDir = "media";
    // Media is bucketed by month under the web root: ifengus/sep26/, ifengus/oct26/.
    // Computed per write, never cached — a long-running process must not keep
    // writing into last month's folder after the rollover.
    private String currentSubDir() {
        return java.time.LocalDate.now(java.time.ZoneId.of("America/Los_Angeles"))
                .format(DateTimeFormatter.ofPattern("MMMyy", java.util.Locale.ENGLISH))
                .toLowerCase();
    }

    /*
    *
    * */
    /** Upload time to the ms, same zone as the month folder: 20261028-095512345 */
    private String uploadStamp() {
        return java.time.LocalDateTime.now(java.time.ZoneId.of("America/Los_Angeles"))
                .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmssSSS"));
    }

    /** "clip.mp4" -> "clip_20261028-095512345.mp4"; no extension -> stamp appended. */
    private String stampedName(String fileName) {
        int dot = fileName.lastIndexOf('.');
        String stamp = uploadStamp();
        return dot > 0
                ? fileName.substring(0, dot) + "_" + stamp + fileName.substring(dot)
                : fileName + "_" + stamp;
    }

    public static void main(String[] args) {
        SpringApplication.run(SpringBootTutorialApplication.class, args);
    }


    private void deleteDirectoryRecursively(Path path) throws IOException {
        Files.walk(path)
                .sorted((a, b) -> b.compareTo(a))
                .forEach(p -> {
                    try { Files.delete(p); } catch (IOException e) { e.printStackTrace(); }
                });
    }



    /**
     * api for video writing.
     * @ temporary pieces then assemble.
     * @ concat public url
     * @ appends that public url for
     */
    /* video handler */
    @PostMapping("/api/ingest/video-chunk")
    public ResponseEntity<?> handleVideoChunk(
            @RequestParam("chunk") MultipartFile chunk,
            @RequestParam("chunkIndex") int chunkIndex,
            @RequestParam("totalChunks") int totalChunks,
            @RequestParam("fileName") String fileName) {

        // Define where to store temporary chunks
        String sanitizedDir = fileName.replaceAll("[^a-zA-Z0-9.-]", "_");
        Path uploadDir = Paths.get("uploads", sanitizedDir);

        /**
         * THIS FUNCTION REPEATEDLY GETS CALLED ANY
         * TIME ONE CHUNK COMES IN, WHICH FOR NOTING IS
         * ONE HTTP POST REQUEST.
         *
         * * THE URL DESTINATION. publicVideoURL. which is the one browser calls.
         * calling browser callible url construction helper method.
         * @writible url into sql: publicVideoUrl
         */

        try {
            if (!Files.exists(uploadDir)) {
                Files.createDirectories(uploadDir);
            }
            // Save part
            Path chunkPath = uploadDir.resolve(fileName + ".part" + chunkIndex);
            Files.write(chunkPath, chunk.getBytes());

            if (chunkIndex == totalChunks - 1) {
                String path = assembleFile(uploadDir, fileName, totalChunks);
                return ResponseEntity.ok(Map.of("message", "Assembly complete", "path", path));
            }
            //this is while not the last chunk.
            return ResponseEntity.accepted().body(Map.of("chunkIndex", chunkIndex));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
        }
    }

    /** Builds and writes @: /opt/homebrew/var/www + media + filename */
    /** Writes WEB_ROOT/<month>/<fileName>; returns "<month>/<fileName>" for the client. */
    private String assembleFile(Path dir, String fileName, int totalChunks) throws IOException {
        String subDir = currentSubDir();
        String storedName = stampedName(fileName);
        Path finalPath = Paths.get(WEB_ROOT, subDir, storedName);
        Files.createDirectories(finalPath.getParent());

        try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(finalPath))) {
            for (int i = 0; i < totalChunks; i++) {
                Path partPath = dir.resolve(fileName + ".part" + i);
                Files.copy(partPath, out);
                Files.delete(partPath);
            }
        }

        deleteDirectoryRecursively(dir);
        return subDir + "/" + storedName;
    }


    /* image handler */
    @PostMapping("/api/ingest/image-upload")
    public ResponseEntity<?> handleImageUpload(@RequestParam("image") MultipartFile image) {
        String fileName = image.getOriginalFilename();
        if (fileName == null || fileName.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "No filename provided"));
        }

        String subDir = currentSubDir();
        String storedName = stampedName(fileName);
        Path finalPath = Paths.get(WEB_ROOT, subDir, storedName);

        try {
            Files.createDirectories(finalPath.getParent());
            Files.copy(image.getInputStream(), finalPath,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            // The month folder is a server-side decision, so the client is
            // told where the file landed rather than guessing.
            return ResponseEntity.ok(Map.of("path", subDir + "/" + storedName));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
        }
    }

    /**
     * api for dashboard fetch and modify.
     * -> pull generic information.
     * * -> pull or delete specific data.
     */
    // --- Handler for Angular Dashboard (untouched — only the editor_db -> editors_db typo fix) ---
    @GetMapping("/api/articles/summary")
    public List<EditorialItemDTO> getArticleSummaries() {
        String sql = "SELECT e.id, e.title, e.category, e.date_time, d.view_count " +
                "FROM editors_db e LEFT JOIN article_display d ON d.editors_db_id = e.id " +
                "ORDER BY e.date_time DESC";
        return jdbcTemplate.query(sql, (rs, rowNum) -> {
            EditorialItemDTO item = new EditorialItemDTO();
            item.setId(rs.getLong("id"));
            item.setTitle(rs.getString("title"));
            item.setCategory(rs.getString("category"));
            // Converting SQL Timestamp to String for the TS interface
            item.setDate_time(rs.getTimestamp("date_time").toString());
            int views = rs.getInt("view_count");
            item.setView_count(rs.wasNull() ? null : views);
            return item;
        });
    }

    // -- handler for article detail --
    @GetMapping("/api/articles/{id}")
    public ResponseEntity<ArticleRequest> getArticleDetail(@PathVariable Long id) {
        String sql = "SELECT * FROM editors_db WHERE id = ?";
        try {
            //n
            ArticleRequest article = jdbcTemplate.queryForObject(sql, (rs, rowNum) -> {
                ArticleRequest req = new ArticleRequest();
                req.setId(rs.getLong("id"));
                req.setTitle(rs.getString("title"));
                req.setSummary(rs.getString("summary"));
                req.setAuthor(rs.getString("author"));
                req.setCategory(rs.getString("category"));
                req.setDate_time(formatDateTimeLocal(rs.getTimestamp("date_time")));
                req.setSection_zone(rs.getString("section_zone"));
                req.setLead_image_url(rs.getString("lead_image_url"));
                req.setLead_image_caption(rs.getString("lead_image_caption"));
                req.setView_count(rs.getInt("view_count"));
                req.setLike_count(rs.getInt("like_count"));
                //null check because intra_section_zone can be null
                int intraZone = rs.getInt("intra_section_zone");
                req.setIntra_section_zone(rs.wasNull() ? null : intraZone);
                req.setCategory_position(rs.getString("category_position"));
                int catIntra = rs.getInt("category_intra");
                req.setCategory_intra(rs.wasNull() ? null : catIntra);

                // One JSON column holds the whole block array — deserialize
                // it once, no per-row mapping and no re-sort needed (the
                // order the editor set is exactly the order stored).
                // Jackson 3's exceptions are unchecked, so this catches
                // RuntimeException rather than IOException.
                String blocksJson = rs.getString("content_blocks");
                if (blocksJson != null) {
                    try {
                        List<ContentBlock> blocks = jsonMapper.readValue(
                                blocksJson, new TypeReference<List<ContentBlock>>() {});
                        req.setContent_blocks(blocks);
                    } catch (RuntimeException e) {
                        req.setContent_blocks(new ArrayList<>());
                    }
                } else {
                    req.setContent_blocks(new ArrayList<>());
                }

                return req; //i
            }, id);

            return ResponseEntity.ok(article);
        } catch (Exception e) {
            // Return 404 if the article doesn't exist
            return ResponseEntity.notFound().build();
        }
    }

    @DeleteMapping("/api/delete")
    public ResponseEntity<?> deleteArticles(@RequestBody List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "No IDs provided for deletion"));
        }

        // One table, no children to clean up — a plain delete is enough now.
        String placeholders = String.join(",", ids.stream().map(id -> "?").toArray(String[]::new));
        String sql = String.format("DELETE FROM editors_db WHERE id IN (%s)", placeholders);

        try {
            int rowsAffected = jdbcTemplate.update(sql, ids.toArray());
            jdbcTemplate.update(
                    String.format("DELETE FROM article_comment WHERE editors_db_id IN (%s)", placeholders),
                    ids.toArray());

            for (Long id : ids) {
                eventPublisher.publish(id, "delete");
            }

            return ResponseEntity.ok().body(Map.of(
                    "message", "Successfully deleted articles",
                    "count", rowsAffected
            ));
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseEntity.internalServerError().body(Map.of("error", "Database error during deletion: " + e.getMessage()));
        }
    }


    //    ------helper methods for ingest
    private static final java.util.Set<String> FRONTS =
            java.util.Set.of("super_main", "main", "sub_main", "tertiary");
    private static final java.util.Set<String> ZONES =
            java.util.Set.of("super_main", "main", "sub_main", "tertiary", "column");
    private static final java.util.Set<String> BOTTOM_STRIP =
            java.util.Set.of("天天話題", "美國觀察", "中美關係");


    /** section_zone minus its front — 'main,column' -> 'column', 'main' -> null. */
    private String stripFront(String sectionZone) {
        if (sectionZone == null) return null;
        java.util.LinkedHashSet<String> keep = new java.util.LinkedHashSet<>();
        for (String part : sectionZone.split(",")) {
            String z = part.trim();
            if (!z.isEmpty() && !FRONTS.contains(z)) keep.add(z);
        }
        return keep.isEmpty() ? null : String.join(",", keep);
    }


    /**
     * 主板底 is a fixed three-category strip. Every article in one of the
     * three is compared by date against its category's current holder, and
     * the newer one always wins, overriding whatever 位置 the editor picked.
     *
     * Loser handling:
     *   - incoming loses  -> keeps the placement it was submitted with,
     *                        unless that placement IS 主板底, in which case
     *                        it goes to 次板底.
     *   - incumbent loses -> demoted to 次板侧 (see demoteFromBottomStrip).
     *
     * Returns the incumbent's id to be demoted AFTER the incoming row lands,
     * or null if there's nothing to demote.
     */
    private Long resolveBottomStrip(ArticleRequest article, String sectionZone, Long selfId) {
        if (!BOTTOM_STRIP.contains(article.getCategory())) return null;

        Timestamp incoming = parseDateTimeLocal(article.getDate_time());

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, date_time FROM editors_db " +
                        "WHERE category = ? AND FIND_IN_SET('main', section_zone) " +
                        "  AND intra_section_zone = 2 AND (? IS NULL OR id <> ?) " +
                        "ORDER BY date_time DESC LIMIT 1",
                article.getCategory(), selfId, selfId);

        boolean inColumn = hasZone(sectionZone, "column");

        if (rows.isEmpty()) {
            // Vacant — incoming takes it.
            seatOnBottomStrip(article, inColumn);
            return null;
        }

        Map<String, Object> incumbent = rows.get(0);

        if (incoming.after((Timestamp) incumbent.get("date_time"))) {
            seatOnBottomStrip(article, inColumn);
            return ((Number) incumbent.get("id")).longValue();
        }

        // Incumbent is newer. Incoming keeps what the editor submitted —
        // except 主板底 itself, which is taken, so it drops to 次板底.
        boolean askedForStrip = hasZone(sectionZone, "main")
                && Integer.valueOf(2).equals(article.getIntra_section_zone());
        if (askedForStrip) {
            article.setSection_zone(inColumn ? "sub_main,column" : "sub_main");
            article.setIntra_section_zone(2);
        }
        return null;
    }
    /**
     * The 次板侧 graveyard. Called only once the replacement row is committed.
     * 栏目 membership is kept if the incumbent had it.
     */
    private void demoteFromBottomStrip(Long id) {
        jdbcTemplate.update(
                "UPDATE editors_db SET " +
                        "section_zone = IF(FIND_IN_SET('column', section_zone), 'sub_main,column', 'sub_main'), " +
                        "intra_section_zone = 1 WHERE id = ?", id);
        eventPublisher.publish(id, "update");
    }

    /**
     * One 'main' per category page. The incoming article takes it; every
     * other holder in the same category is cleared, matching the one-off
     * cleanup. Ids are read first so each bumped row reaches HomePageSync.
     * Called only once the incoming row is committed.
     */
    private void bumpCategoryMain(Long selfId, String category) {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM editors_db " +
                        "WHERE category = ? AND FIND_IN_SET('main', category_position) AND id <> ?",
                Long.class, category, selfId);
        if (ids.isEmpty()) return;

        jdbcTemplate.update(
                "UPDATE editors_db SET category_position = NULL " +
                        "WHERE category = ? AND FIND_IN_SET('main', category_position) AND id <> ?",
                category, selfId);

        for (Long id : ids) eventPublisher.publish(id, "update");
    }

    private boolean resolveCategoryMain(ArticleRequest article, Long selfId) {
        if (!hasZone(article.getCategory_position(), "main")) return false;

        Timestamp incoming = parseDateTimeLocal(article.getDate_time());

        List<Timestamp> rows = jdbcTemplate.queryForList(
                "SELECT date_time FROM editors_db " +
                        "WHERE category = ? AND FIND_IN_SET('main', category_position) " +
                        "  AND (? IS NULL OR id <> ?) " +
                        "ORDER BY date_time DESC LIMIT 1",
                Timestamp.class, article.getCategory(), selfId, selfId);

        if (rows.isEmpty() || incoming.after(rows.get(0))) return true;

        // Incumbent is newer: incoming does not take 'main'.
        article.setCategory_position(hasZone(article.getCategory_position(), "column") ? "column" : null);
        return false;
    }

    private void seatOnBottomStrip(ArticleRequest article, boolean inColumn) {
        article.setSection_zone(inColumn ? "main,column" : "main");
        article.setIntra_section_zone(2);
    }

    private boolean hasZone(String sectionZone, String zone) {
        if (sectionZone == null) return false;
        for (String z : sectionZone.split(",")) if (zone.equals(z.trim())) return true;
        return false;
    }



    /**
     * The UI can't produce two fronts, so this isn't validation an editor
     * will ever hit — it's a guard against a hand-rolled POST. One member
     * outside the SET definition makes MariaDB reject the whole value, not
     * just that member, so unknowns are dropped rather than passed through.
     */
    private String normalizeSectionZone(String raw) {
        if (raw == null || raw.isBlank()) return null;
        java.util.LinkedHashSet<String> keep = new java.util.LinkedHashSet<>();
        boolean frontTaken = false;
        for (String part : raw.split(",")) {
            String z = part.trim();
            if (!ZONES.contains(z)) continue;
            if (FRONTS.contains(z)) {
                if (frontTaken) continue;
                frontTaken = true;
            }
            keep.add(z);
        }
        return keep.isEmpty() ? null : String.join(",", keep);
    }

    private static final java.util.Set<String> CATEGORY_POSITIONS =
            java.util.Set.of("main", "column");

    /**
     * Same guard as normalizeSectionZone: one member outside
     * SET('main','column') makes MariaDB reject the whole value, so unknowns
     * are dropped. The UI sends '' for "no placement" — stored as NULL, like
     * section_zone.
     */
    private String normalizeCategoryPosition(String raw) {
        if (raw == null || raw.isBlank()) return null;
        java.util.LinkedHashSet<String> keep = new java.util.LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String z = part.trim();
            if (CATEGORY_POSITIONS.contains(z)) keep.add(z);
        }
        return keep.isEmpty() ? null : String.join(",", keep);
    }

    private boolean hasFront(String sectionZone) {
        if (sectionZone == null) return false;
        for (String z : sectionZone.split(",")) if (FRONTS.contains(z.trim())) return true;
        return false;
    }


    @GetMapping("/api/search")
    public ResponseEntity<?> search(@RequestParam("q") String q,
                                    @RequestParam(value = "limit", defaultValue = "10") int limit) {
        String query = q.strip();
        if (query.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Empty query"));
        }
        if (query.length() > 200) query = query.substring(0, 200);
        int k = Math.max(1, Math.min(limit, 50));

        byte[] vec;
        try {
            vec = titleEmbedder.embed(query, "RETRIEVAL_QUERY");
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseEntity.status(502).body(Map.of("error", "Embedding failed"));
        }

        /*the search step*/
        // ORDER BY the distance expression + LIMIT is what lets MariaDB
        // walk the HNSW index instead of scanning every row.
        String sql = "SELECT id, title, category, date_time FROM editors_db " +
                "ORDER BY VEC_DISTANCE_COSINE(embedding, ?) LIMIT ?";
        List<EditorialItemDTO> items = jdbcTemplate.query(sql, (rs, rowNum) -> {
            EditorialItemDTO item = new EditorialItemDTO();
            item.setId(rs.getLong("id"));
            item.setTitle(rs.getString("title"));
            item.setCategory(rs.getString("category"));
            item.setDate_time(rs.getTimestamp("date_time").toString());
            return item;
        }, vec, k);

        // Views filled in afterwards, not joined: a join on the vector query
        // risks MariaDB dropping the HNSW index path.
        attachViewCounts(items);

        return ResponseEntity.ok(items);
    }

    /** Sets view_count on each item from article_display; stays null if not synced/published. */
    private void attachViewCounts(List<EditorialItemDTO> items) {
        if (items.isEmpty()) return;
        Map<Long, EditorialItemDTO> byId = new java.util.HashMap<>();
        for (EditorialItemDTO it : items) byId.put(it.getId(), it);
        String placeholders = String.join(",", java.util.Collections.nCopies(byId.size(), "?"));
        jdbcTemplate.query(
                "SELECT editors_db_id, view_count FROM article_display WHERE editors_db_id IN (" + placeholders + ")",
                rs -> { byId.get(rs.getLong("editors_db_id")).setView_count(rs.getInt("view_count")); },
                byId.keySet().toArray());
    }

    /**
     * ingest metadata + content_blocks (Tiptap JSON, media urls, captions,
     * alignment — everything the editor produced) as one row, one write.
     * @param article
     * @return
     */
    @PostMapping("/api/ingest")
    public ResponseEntity<?> ingest(@RequestBody ArticleRequest article) {
        Long articleId = article.getId();

        // Jackson 3 exceptions are unchecked, so no try/catch needed here —
        // a serialization failure falls through to the outer handler below.
        int viewCount = article.getView_count() == null || article.getView_count() < 0
                ? 0 : article.getView_count();
        int likeCount = article.getLike_count() == null || article.getLike_count() < 0
                ? 0 : article.getLike_count();

        List<ContentBlock> blocks = article.getContent_blocks() != null
                ? article.getContent_blocks() : new ArrayList<>();

        String blocksJson = jsonMapper.writeValueAsString(blocks);
        boolean isUpdate = articleId != null && articleId > 0;

        String sectionZone = normalizeSectionZone(article.getSection_zone());
        // 排列 belongs to a front. 栏目-only placement has no slot number,
        // and intra_section_zone is tinyint UNSIGNED — the old -1 sentinel
        // could never have stored anyway.
        if (!hasFront(sectionZone)) {
            article.setIntra_section_zone(null);
        }

        // Category page: one 'main' per category, newest date_time wins.
        // Resolved before the write so a losing article is stored without it.
        article.setCategory_position(normalizeCategoryPosition(article.getCategory_position()));
//        boolean seatCategoryMain = resolveCategoryMain(article, isUpdate ? articleId : null);
        if (!hasZone(article.getCategory_position(), "main")) {
            article.setCategory_intra(null);
        }

        Long toDemote = resolveBottomStrip(article, sectionZone, isUpdate ? articleId : null);
        try {
            if (isUpdate) {
                String updateSql = "UPDATE editors_db SET title=?, summary=?, author=?, category=?, " +
                        "date_time=?, section_zone=?, intra_section_zone=?, category_position=?, category_intra=?, " +
                        "lead_image_url=?, lead_image_caption=?, content_blocks=?, view_count=?, like_count=? WHERE id=?";
                jdbcTemplate.update(updateSql,
                        article.getTitle(), article.getSummary(), article.getAuthor(), article.getCategory(),
                        parseDateTimeLocal(article.getDate_time()), article.getSection_zone(),
                        article.getIntra_section_zone(), article.getCategory_position(), article.getCategory_intra(),
                        article.getLead_image_url(), article.getLead_image_caption(),
                        blocksJson, viewCount, likeCount, articleId);
            } else {
                String insertSql = "INSERT INTO editors_db (title, summary, author, category, " +
                        "date_time, section_zone, intra_section_zone, category_position, category_intra, " +
                        "lead_image_url, lead_image_caption, content_blocks, view_count, like_count) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

                KeyHolder keyHolder = new GeneratedKeyHolder();
                jdbcTemplate.update(connection -> {
                    PreparedStatement ps = connection.prepareStatement(insertSql, Statement.RETURN_GENERATED_KEYS);
                    ps.setString(1, article.getTitle());
                    ps.setString(2, article.getSummary());
                    ps.setString(3, article.getAuthor());
                    ps.setString(4, article.getCategory());
                    ps.setTimestamp(5, parseDateTimeLocal(article.getDate_time()));
                    ps.setString(6, article.getSection_zone());
                    if (article.getIntra_section_zone() != null) {
                        ps.setInt(7, article.getIntra_section_zone());
                    } else {
                        ps.setNull(7, java.sql.Types.TINYINT);
                    }
                    ps.setString(8, article.getCategory_position());
                    if (article.getCategory_intra() != null) {
                        ps.setInt(9, article.getCategory_intra());
                    } else {
                        ps.setNull(9, java.sql.Types.TINYINT);
                    }
                    ps.setString(10, article.getLead_image_url());
                    ps.setString(11, article.getLead_image_caption());
                    ps.setString(12, blocksJson);
                    ps.setInt(13, viewCount);
                    ps.setInt(14, likeCount);
                    return ps;
                }, keyHolder);

                articleId = keyHolder.getKey().longValue();
            }

            if (toDemote != null) demoteFromBottomStrip(toDemote);

//            if (seatCategoryMain) bumpCategoryMain(articleId, article.getCategory());

            eventPublisher.publish(articleId, isUpdate ? "update" : "insert");

            titleEmbedder.embedAsync(articleId, article.getTitle());


            return ResponseEntity.ok().body(Map.of("message", "Article saved successfully", "id", articleId));

        } catch (Exception e) {
            e.printStackTrace();
            return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
        }
    }

    /*
    * handling paste.
    * */
    @PostMapping("/api/ingest/image-from-url")
    public ResponseEntity<?> handleImageFromUrl(@RequestBody Map<String, String> body) {
        String src = body == null ? null : body.get("url");
        if (src == null || src.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "No url provided"));
        }

        try {
            java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                    .followRedirects(java.net.http.HttpClient.Redirect.NORMAL)
                    .build();

            java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder()
                    .uri(java.net.URI.create(src))
                    .GET()
                    .build();

            java.net.http.HttpResponse<InputStream> res = client.send(
                    req, java.net.http.HttpResponse.BodyHandlers.ofInputStream());

            if (res.statusCode() != 200) {
                return ResponseEntity.badRequest().body(
                        Map.of("error", "Source returned " + res.statusCode()));
            }

            String contentType = res.headers().firstValue("content-type").orElse("");
            if (!contentType.startsWith("image/")) {
                return ResponseEntity.badRequest().body(
                        Map.of("error", "Not an image: " + contentType));
            }

            String ext = contentType.substring("image/".length()).split(";")[0].trim();
            if (ext.isEmpty()) ext = "jpg";
            String fileName = "pasted-" + System.currentTimeMillis() + "." + ext;

            String subDir = currentSubDir();
            Path finalPath = Paths.get(WEB_ROOT, subDir, fileName);
            Files.createDirectories(finalPath.getParent());

            try (InputStream in = res.body()) {
                Files.copy(in, finalPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }

            return ResponseEntity.ok(Map.of("path", subDir + "/" + fileName));

        } catch (Exception e) {
            e.printStackTrace();
            return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
        }
    }
}


class ArticleRequest {
    private Long id;
    private String title;
    private String summary;
    private String author;
    private String category;
    private String date_time;
    private String section_zone;
    private Integer intra_section_zone;
    private String lead_image_url;
    private String lead_image_caption;

    private List<ContentBlock> content_blocks;
    private Integer view_count;

    private String category_position;
    private Integer category_intra;

    private Integer like_count;


    // Getters and Setters
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getSummary() { return summary; }
    public void setSummary(String summary) { this.summary = summary; }
    public String getAuthor() { return author; }
    public void setAuthor(String author) { this.author = author; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public String getDate_time() { return date_time; }
    public void setDate_time(String date_time) { this.date_time = date_time; }
    public String getSection_zone() { return section_zone; }
    public void setSection_zone(String section_zone) { this.section_zone = section_zone; }
    public Integer getIntra_section_zone() { return intra_section_zone; }
    public void setIntra_section_zone(Integer intra_section_zone) { this.intra_section_zone = intra_section_zone; }
    public String getLead_image_url() { return lead_image_url; }
    public void setLead_image_url(String lead_image_url) { this.lead_image_url = lead_image_url; }
    public String getLead_image_caption() { return lead_image_caption; }
    public void setLead_image_caption(String lead_image_caption) { this.lead_image_caption = lead_image_caption; }
    /*block data getters and setters*/
    public List<ContentBlock> getContent_blocks() { return content_blocks; }
    public void setContent_blocks(List<ContentBlock> blocks) { this.content_blocks = blocks; }
    // Add Getter and Setter for ID
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Integer getView_count() { return view_count; }
    public void setView_count(Integer view_count) { this.view_count = view_count; }
    public String getCategory_position() { return category_position; }
    public void setCategory_position(String category_position) { this.category_position = category_position; }
    public Integer getCategory_intra() { return category_intra; }
    public void setCategory_intra(Integer category_intra) { this.category_intra = category_intra; }

    public Integer getLike_count() { return like_count; }
    public void setLike_count(Integer like_count) { this.like_count = like_count; }

}

/**
 * One shape for every block type — mirrors the frontend's BlockDTO exactly.
 * content_json is ProseMirror JSON (paragraph blocks only); media_url/
 * caption/align are image/video blocks only. Jackson leaves whichever
 * fields don't apply as null on both sides, same as the frontend does.
 */
class ContentBlock {
    private String type; // 'paragraph', 'image', 'video'
    private Integer order_id;
    // Map, not JsonNode: ProseMirror JSON is an arbitrary nested tree, and a
    // Map<String,Object> represents it fully without binding this DTO to a
    // specific Jackson version's node classes. Spring Boot 4's HTTP layer
    // (Jackson 3) and the local mapper (Jackson 2) can both handle it.
    private Map<String, Object> content_json;
    private String media_url;
    private String caption;
    private String align; // 'left' | 'center' | 'right' — image/video only

    // Getters and Setters
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public Integer getOrder_id() { return order_id; }
    public void setOrder_id(Integer id) { this.order_id = id; }
    public Map<String, Object> getContent_json() { return content_json; }
    public void setContent_json(Map<String, Object> content_json) { this.content_json = content_json; }
    public String getMedia_url() { return media_url; }
    public void setMedia_url(String u) { this.media_url = u; }
    public String getCaption() { return caption; }
    public void setCaption(String caption) { this.caption = caption; }
    public String getAlign() { return align; }
    public void setAlign(String align) { this.align = align; }
}

/**
 * DTO matching the TypeScript interface:
 * interface EditorialItem { id: number; title: string; date_time: string; }
 */
class EditorialItemDTO {
    private Long id;
    private String title;
    private String category;
    private String date_time;
    private Integer view_count;

    // Getters and Setters
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }

    public String getDate_time() { return date_time; }
    public void setDate_time(String date_time) { this.date_time = date_time; }

    public Integer getView_count() { return view_count; }
    public void setView_count(Integer view_count) { this.view_count = view_count; }
}


@Configuration
class SecurityConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public InMemoryUserDetailsManager userDetailsService(
            @Value("${pstv_m_usr}")  String mUsr,  @Value("${pstv_m_pswd}")  String mPswd,
            @Value("${pstv_e1_usr}") String e1Usr, @Value("${pstv_e1_pswd}") String e1Pswd,
            @Value("${pstv_e2_usr}") String e2Usr, @Value("${pstv_e2_pswd}") String e2Pswd,
            @Value("${pstv_e3_usr}") String e3Usr, @Value("${pstv_e3_pswd}") String e3Pswd,
            @Value("${pstv_a1_usr}") String a1Usr, @Value("${pstv_a1_pswd}") String a1Pswd) {

        PasswordEncoder enc = passwordEncoder();

        UserDetails manager = User.builder()
                .username(mUsr).password(enc.encode(mPswd)).roles("EDITOR").build();
        UserDetails e1 = User.builder()
                .username(e1Usr).password(enc.encode(e1Pswd)).roles("EDITOR").build();
        UserDetails e2 = User.builder()
                .username(e2Usr).password(enc.encode(e2Pswd)).roles("EDITOR").build();
        UserDetails e3 = User.builder()
                .username(e3Usr).password(enc.encode(e3Pswd)).roles("EDITOR").build();
        UserDetails a1 = User.builder()
                .username(a1Usr).password(enc.encode(a1Pswd)).roles("EDITOR").build();

        return new InMemoryUserDetailsManager(manager, e1, e2, e3, a1);
    }
    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                // 1. Allow CORS pre-flight requests
                .cors(withDefaults())
                // 2. Disable CSRF for your ingest APIs (or configure for tokens)
                .csrf(csrf -> csrf.disable())
                .authorizeHttpRequests(auth -> auth
                        // 3. Allow anyone to see the login/static assets if needed
                        .requestMatchers("/favicon.ico", "/*.js", "/*.css").permitAll()
                        // 4. Everything else requires authentication
                        .anyRequest().authenticated()
                )
                // 5. Use the default form login
                .formLogin(withDefaults());
        return http.build();
    }
}

@Configuration
class RabbitConfig {

    @Bean
    public EditorsDbEventPublisher editorsDbEventPublisher(
            @Value("${rabbit.host:localhost}") String host,
            @Value("${rabbit_mq_port}") int port,
            @Value("${rabbit_user}") String user,
            @Value("${rabbit_pswd}") String pass) {

        return new EditorsDbEventPublisher(host, port, user, pass);
    }
}
