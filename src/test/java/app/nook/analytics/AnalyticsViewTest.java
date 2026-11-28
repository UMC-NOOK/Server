package app.nook.analytics;

import app.nook.global.common.AbstractPostgresContainerTests;
import app.nook.global.config.QueryDslConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * analytics 스키마 view 통합 테스트 (Flyway 마이그레이션 적용 후 실DB 조회)
 */
@DataJpaTest
@ActiveProfiles("test")
@Import(QueryDslConfig.class)
class AnalyticsViewTest extends AbstractPostgresContainerTests {

    private static final LocalDateTime SIGNUP = LocalDateTime.of(2026, 11, 2, 10, 0);

    @Autowired
    private JdbcTemplate jdbc;

    private long bookId;

    @BeforeEach
    void setUp() {
        bookId = jdbc.queryForObject(
                "INSERT INTO book (title) VALUES ('analytics') RETURNING book_id", Long.class);
    }

    @Test
    @DisplayName("자정을 넘긴 세션은 한 행으로 합치고, 진행 중 포커스는 뺀다")
    void focusSessions_자정분할_합치기_진행중_제외() {
        long userId = insertUser("USER");
        long libraryId = insertLibrary(userId, "READING", null);
        UUID split = UUID.randomUUID();
        insertFocus(libraryId, split, at(23, 50, 0), at(0, 0, 1), 600);
        insertFocus(libraryId, split, at(0, 0, 1), at(0, 10, 1), 600);
        insertFocus(libraryId, UUID.randomUUID(), at(12, 0, 2), null, null);

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT count(*) OVER () AS cnt, started_at, ended_at, duration_sec "
                        + "FROM analytics.focus_sessions WHERE user_id = ?", userId);

        assertThat(row.get("cnt")).isEqualTo(1L);
        assertThat(row.get("started_at")).isEqualTo(ts(at(23, 50, 0)));
        assertThat(row.get("ended_at")).isEqualTo(ts(at(0, 10, 1)));
        assertThat(((Number) row.get("duration_sec")).longValue()).isEqualTo(1200L);
    }

    @Test
    @DisplayName("user_facts의 첫 10분 포커스는 600초 이상 완료 세션만 센다")
    void userFacts_10분_기준() {
        long userId = insertUser("USER");
        long libraryId = insertLibrary(userId, "FINISHED", java.time.LocalDate.of(2026, 11, 5));
        insertFocus(libraryId, UUID.randomUUID(), at(9, 0, 1), at(9, 9, 1), 599);
        insertFocus(libraryId, UUID.randomUUID(), at(9, 0, 2), at(9, 10, 2), 600);
        jdbc.update("INSERT INTO records (library_id, content, created_date) VALUES (?, 'r', ?)",
                libraryId, ts(at(20, 0, 3)));

        Map<String, Object> facts = jdbc.queryForMap(
                "SELECT * FROM analytics.user_facts WHERE user_id = ?", userId);

        assertThat(facts.get("first_focus_ended_at")).isEqualTo(ts(at(9, 9, 1)));
        assertThat(facts.get("first_10min_focus_at")).isEqualTo(ts(at(9, 10, 2)));
        assertThat(facts.get("first_record_at")).isEqualTo(ts(at(20, 0, 3)));
        assertThat(facts).doesNotContainKeys("email", "provider_id", "nick_name", "profile_image_key");
        assertThat(count("analytics.finished_books", userId)).isEqualTo(1);
        assertThat(count("analytics.records_created", userId)).isEqualTo(1);
    }

    @Test
    @DisplayName("ADMIN 계정은 모든 view에서 빠진다")
    void admin_제외() {
        long adminId = insertUser("ADMIN");
        long libraryId = insertLibrary(adminId, "FINISHED", java.time.LocalDate.of(2026, 11, 5));
        insertFocus(libraryId, UUID.randomUUID(), at(9, 0, 1), at(9, 30, 1), 1800);
        jdbc.update("INSERT INTO records (library_id, content, created_date) VALUES (?, 'r', ?)",
                libraryId, ts(at(20, 0, 1)));

        assertThat(count("analytics.user_facts", adminId)).isZero();
        assertThat(count("analytics.focus_sessions", adminId)).isZero();
        assertThat(count("analytics.finished_books", adminId)).isZero();
        assertThat(count("analytics.records_created", adminId)).isZero();
    }

    private long insertUser(String role) {
        return jdbc.queryForObject(
                "INSERT INTO users (status, role, provider, email, created_date) "
                        + "VALUES ('ACTIVE', ?, 'KAKAO', ?, ?) RETURNING id",
                Long.class, role, UUID.randomUUID() + "@test.com", ts(SIGNUP));
    }

    private long insertLibrary(long userId, String status, java.time.LocalDate endedAt) {
        return jdbc.queryForObject(
                "INSERT INTO library (reading_status, user_id, book_id, page, ended_at, created_date) "
                        + "VALUES (?, ?, ?, 0, ?, ?) RETURNING library_id",
                Long.class, status, userId, bookId, endedAt, ts(SIGNUP.plusHours(1)));
    }

    private void insertFocus(long libraryId, UUID sessionId, LocalDateTime start, LocalDateTime end, Integer sec) {
        jdbc.update("INSERT INTO focuses (library_id, session_id, started_at, ended_at, duration_sec) "
                + "VALUES (?, ?, ?, ?, ?)", libraryId, sessionId, ts(start), end == null ? null : ts(end), sec);
    }

    private int count(String view, long userId) {
        return jdbc.queryForObject("SELECT count(*) FROM " + view + " WHERE user_id = ?", Integer.class, userId);
    }

    /** 가입 다음 날(dayOffset=1)부터 센 시각 */
    private static LocalDateTime at(int hour, int minute, int dayOffset) {
        return SIGNUP.toLocalDate().plusDays(dayOffset).atTime(hour, minute);
    }

    private static Timestamp ts(LocalDateTime t) {
        return Timestamp.valueOf(t);
    }
}
