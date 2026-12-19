package com.example.demo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;

import java.util.List;

import java.util.Map;

@SpringBootApplication
public class SpringBootTutorialApplication {
    public static void main(String[] args) {
        SpringApplication.run(SpringBootTutorialApplication.class, args);
    }
}

class Article {
    public String id;
    public String slug;
    public String title;
    public String summary;
    public String image;
    public String category;

    /**
     * home_page.section_zone is a MariaDB SET('main','sub_main','tertiary','column').
     * It travels as the comma-joined string the driver returns — 'main',
     * 'sub_main,column', 'column' — always in SET-DEFINITION order regardless
     * of write order. Deliberately NOT split into a List here: the frontend
     * does membership tests on it, and a String survives the JSON boundary
     * without either side agreeing on an ordering.
     */
    public String section_zone;

    /** 排列 within the chosen front: 0 = 中心, 1 = 侧, 2 = 底. Null for 栏目-only rows. */
    public Integer intra_section_zone;

    //article object constructor
    public Article() {}
}

class PageDataDTO {
    public List<Article> articlePool;
}


@RestController
@RequestMapping("/api")
class NewsController {

    private final JdbcTemplate jdbcTemplate;

    public NewsController(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * SET MEMBERSHIP, NOT EQUALITY.
     *
     * section_zone can hold two members at once ('sub_main,column'), so
     * `section_zone = 'sub_main'` silently misses every article that is
     * also in 栏目. FIND_IN_SET is the only correct test. There is no index
     * to lose by using it — the column was never indexed and the table is
     * scanned regardless.
     */
    /** 美國觀察 rows ordered as 美洲頭條. Official category untouched. */
    private static final String HEADLINE_OVERRIDE_IDS = "1391";

    private static final String CATEGORY_RANK =
            "FIELD(CASE WHEN category = '誠聘英才Career' OR id IN (" + HEADLINE_OVERRIDE_IDS + ") " +
                    "THEN '美洲頭條' ELSE category END, " +
                    "'美洲頭條', '中美關係','美國觀察', '工商新聞', " +
                    "'CES消費電子展', '天天話題', '出海專區', '美洲台探訪', '商務合作','西望成都','際會')";

    private static final String FRONT_OF =
            "CASE WHEN FIND_IN_SET('super_main', section_zone) THEN 'super_main' " +
                    "     WHEN FIND_IN_SET('main', section_zone) THEN 'main' " +
                    "     WHEN FIND_IN_SET('sub_main', section_zone) THEN 'sub_main' " +
                    "     WHEN FIND_IN_SET('tertiary', section_zone) THEN 'tertiary' END";

    private static final int ROTISSERIE_CAP = 5;

    private static final String LIVE_CATEGORIES =
            "'美洲頭條','天天話題','美國觀察','中美關係','工商新聞','出海專區'," +
                    "'CES消費電子展','美洲台探訪','商務合作','西望成都', '際會', '誠聘英才Career'";

    //for removing the front when an item gets in through column at the end of the where clause.
    private static final String FRONT_PASSES =
            "(  (front = 'super_main' AND intra_section_zone = 0 AND rn_slot <= 1) " +
                    " OR (front = 'main'     AND intra_section_zone = 0 AND rn_slot <= " + ROTISSERIE_CAP + ") " +
                    " OR (front = 'sub_main' AND intra_section_zone = 0 AND rn_slot <= 1) " +
                    " OR (front = 'tertiary' AND intra_section_zone = 0 AND rn_slot <= 1) " +
                    " OR (front IS NOT NULL  AND intra_section_zone = 1 AND rn_slot <= 4) " +
                    " OR (front IS NOT NULL  AND intra_section_zone = 2 AND rn_slot <= 3) )";

    @GetMapping("/home-page")
    public PageDataDTO getHomePageData() {
        PageDataDTO data = new PageDataDTO();


        // 侧 AND 底 ARE CAPPED PER FRONT, PER SLOT.
//
// rn_slot ranks within (front, 排列), so 主板's sides and 次板's sides are
// separate races and neither crowds the other. Three each: the 底 grid is
// three columns wide and the side rail holds three before it outruns the
// lead image beside it.
//
// 中心 is deliberately uncapped — on 主板 it is the rotisserie, whose
// plurality is the feature, and on the other two a second 中心 is an
// editorial mistake the frontend already warns about. Capping it would
// hide that.
//
// A row on a front AND in 栏目 can pass on its 栏目 rank alone, so an
// over-cap side still reaches the page and the frontend still places it in
// both. Rare, and dropping a 栏目 article to enforce a front cap is worse.

        String sql =
                "SELECT id, slug, title, dek, category, " +
                        "       CASE WHEN " + FRONT_PASSES + " THEN raw_zone ELSE 'column' END AS section_zone, " +
                        "       CASE WHEN " + FRONT_PASSES + " THEN raw_intra ELSE NULL END AS intra_section_zone, " +
                        "       cover_media_url " +
                        "FROM ( " +
                        "  SELECT h.id, h.slug, h.title, h.dek, h.category, h.cover_media_url, h.date_time, " +
                        "         h.section_zone AS raw_zone, " +
                        "         h.intra_section_zone AS raw_intra, " +
                        "         h.intra_section_zone AS intra_section_zone, " +
                        "         " + FRONT_OF + " AS front, " +
                        "         (FIND_IN_SET('column', h.section_zone) > 0) AS is_column, " +
                        "         ROW_NUMBER() OVER ( " +
                        "           PARTITION BY " + FRONT_OF + ", h.intra_section_zone " +
                        "           ORDER BY h.date_time DESC) AS rn_slot, " +
                        "         ROW_NUMBER() OVER ( " +
                        "           PARTITION BY h.category, (FIND_IN_SET('column', h.section_zone) > 0) " +
                        "           ORDER BY h.date_time DESC) AS rn_col " +
                        "  FROM home_page h " +
                        "  WHERE h.section_zone IS NOT NULL AND h.section_zone <> '' " +
                        "    AND h.category IN (" + LIVE_CATEGORIES + ") " +
                        ") ranked " +
                        "WHERE " + FRONT_PASSES + " OR (is_column AND rn_col <= 4) " +
                        "ORDER BY " + CATEGORY_RANK + " = 0, " + CATEGORY_RANK + ", date_time DESC";
        data.articlePool = queryArticles(sql);

        return data;
    }

    @GetMapping("/careers")
    public ResponseEntity<Map<String, String>> careersSlug() {
        List<String> slugs = jdbcTemplate.queryForList(
                "SELECT slug FROM article_display " +
                        "WHERE category = '誠聘英才Career' AND state = 'published' " +
                        "ORDER BY published_at DESC LIMIT 1",
                String.class
        );
        return slugs.isEmpty()
                ? ResponseEntity.notFound().build()
                : ResponseEntity.ok(Map.of("slug", slugs.get(0)));
    }

    @GetMapping("/category/{name}")
    public PageDataDTO getCategoryPageData(@PathVariable String name) {
        PageDataDTO data = new PageDataDTO();

        // Pure time order. Slot assignment (中心 / 栏目 / 侧) is a time rule
        // applied on the frontend; nothing here reads category placement.
        String sql =
                "SELECT id, slug, title, dek, category, section_zone, intra_section_zone, cover_media_url " +
                        "FROM home_page " +
                        "WHERE category = ? " +
                        "ORDER BY date_time DESC " +
                        "LIMIT 100";

        data.articlePool = queryArticles(sql, name);

        return data;
    }

    private List<Article> queryArticles(String sql, Object... args) {
        return jdbcTemplate.query(sql, (rs, rowNum) -> {
            Article a = new Article();
            a.id = String.valueOf(rs.getLong("id"));
            a.slug = rs.getString("slug");
            a.title = rs.getString("title");
            a.summary = rs.getString("dek");        // home_page.dek -> Article.summary
            a.category = rs.getString("category");

            // getString on a SET column returns the comma form; no parsing here.
            a.section_zone = rs.getString("section_zone");

            a.intra_section_zone = rs.getObject("intra_section_zone") != null
                    ? rs.getInt("intra_section_zone")
                    : null;


            // One cover column, image only. No child-table lookup.
            a.image = rs.getString("cover_media_url");

            return a;
        }, args);
    }
}