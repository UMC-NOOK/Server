-- Metabase 등 분석 도구가 읽는 view. 분석 계정은 이 스키마만 SELECT한다 (GRANT는 운영 작업).
-- 이 view가 참조하는 원본 컬럼을 바꾸는 마이그레이션은 그 안에서 view를 DROP 후 다시 만든다.
-- 지우는 순서: user_facts -> focus_sessions
CREATE SCHEMA IF NOT EXISTS analytics;

-- 완료된 포커스 세션 1개 = 1행. KST 자정 분할 행은 session_id로 합치고, 진행 중(ended_at IS NULL)은 뺀다.
CREATE VIEW analytics.focus_sessions AS
SELECT l.user_id,
       f.session_id,
       min(f.started_at)   AS started_at,
       max(f.ended_at)     AS ended_at,
       sum(f.duration_sec) AS duration_sec
FROM focuses f
JOIN library l ON l.library_id = f.library_id
JOIN users u ON u.id = l.user_id
WHERE f.ended_at IS NOT NULL
  AND COALESCE(u.role, 'USER') <> 'ADMIN'
GROUP BY l.user_id, f.session_id;

-- 회원 1명 = 1행. 개인정보 컬럼(email, provider_id, nick_name, profile_image_key)은 넣지 않는다.
CREATE VIEW analytics.user_facts AS
SELECT u.id                      AS user_id,
       u.provider,
       u.status,
       u.created_date            AS signed_up_at,
       u.onboarding_completed_at,
       b.first_book_at,
       s.first_focus_started_at,
       s.first_focus_ended_at,
       s.first_10min_focus_at,
       r.first_record_at
FROM users u
LEFT JOIN (
    SELECT user_id, min(created_date) AS first_book_at
    FROM library
    GROUP BY user_id
) b ON b.user_id = u.id
LEFT JOIN (
    SELECT user_id,
           min(started_at)                                 AS first_focus_started_at,
           min(ended_at)                                   AS first_focus_ended_at,
           min(ended_at) FILTER (WHERE duration_sec >= 600) AS first_10min_focus_at
    FROM analytics.focus_sessions
    GROUP BY user_id
) s ON s.user_id = u.id
LEFT JOIN (
    SELECT l.user_id, min(rc.created_date) AS first_record_at
    FROM records rc
    JOIN library l ON l.library_id = rc.library_id
    GROUP BY l.user_id
) r ON r.user_id = u.id
WHERE COALESCE(u.role, 'USER') <> 'ADMIN';

-- 현재 완독 상태인 서재 도서 1권 = 1행
CREATE VIEW analytics.finished_books AS
SELECT l.user_id,
       l.library_id,
       l.ended_at AS finished_on
FROM library l
JOIN users u ON u.id = l.user_id
WHERE l.reading_status = 'FINISHED'
  AND COALESCE(u.role, 'USER') <> 'ADMIN';

-- 독서 기록 1개 = 1행
CREATE VIEW analytics.records_created AS
SELECT l.user_id,
       rc.record_id,
       rc.created_date AS created_at
FROM records rc
JOIN library l ON l.library_id = rc.library_id
JOIN users u ON u.id = l.user_id
WHERE COALESCE(u.role, 'USER') <> 'ADMIN';
