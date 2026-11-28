# Flyway 마이그레이션 가이드

NOOK 서버의 PostgreSQL 스키마는 Flyway 마이그레이션으로 관리합니다. 모든 마이그레이션은 `src/main/resources/db/migration`에 둡니다.

## 버전 규칙

신규 마이그레이션은 UTC 기준 날짜와 시간을 사용합니다.

```text
VyyyyMMdd_HHmmss__snake_case_description.sql
```

예시는 다음과 같습니다.

```text
V20260814_063000__add_library_status_index.sql
```

- `yyyyMMdd`는 UTC 날짜입니다.
- `HHmmss`는 UTC 시간입니다.
- 설명은 변경 목적이 드러나는 영문 소문자 `snake_case`로 작성합니다.
- 동일한 초에 여러 마이그레이션을 만들었다면 각각 다른 타임스탬프를 사용합니다.

기존 `V1`부터 `V6`까지는 날짜 규칙 도입 전에 생성된 레거시 마이그레이션입니다. Flyway 적용 이력을 보존하기 위해 이름과 내용을 변경하지 않습니다.

## 파일 생성

저장소 루트에서 다음 명령을 실행하고 `description`을 실제 변경 내용으로 바꿉니다.

```bash
touch "src/main/resources/db/migration/V$(date -u +%Y%m%d_%H%M%S)__description.sql"
```

예를 들어 서재 상태 인덱스를 추가한다면 다음과 같이 생성합니다.

```bash
touch "src/main/resources/db/migration/V$(date -u +%Y%m%d_%H%M%S)__add_library_status_index.sql"
```

## 작성 원칙

1. 하나의 마이그레이션에는 하나의 명확한 목적만 담습니다.
2. 공유 브랜치에 병합된 마이그레이션은 수정, 삭제하거나 이름을 바꾸지 않습니다.
3. 이미 적용된 변경을 보완해야 한다면 더 높은 버전의 새 마이그레이션으로 roll-forward 합니다.
4. 애플리케이션 코드와 스키마 변경의 배포 순서를 고려해 이전 버전과의 호환성을 유지합니다.
5. Flyway의 `out-of-order` 옵션은 활성화하지 않습니다.

## analytics view가 참조하는 컬럼 변경

`analytics` 스키마의 view는 Metabase 대시보드가 읽는 분석용 view입니다. view가 참조하는 컬럼은 다음과 같습니다.

| 테이블 | 컬럼 |
| --- | --- |
| `users` | `id`, `role`, `provider`, `status`, `created_date`, `onboarding_completed_at` |
| `library` | `library_id`, `user_id`, `reading_status`, `ended_at`, `created_date` |
| `focuses` | `library_id`, `session_id`, `started_at`, `ended_at`, `duration_sec` |
| `records` | `record_id`, `library_id`, `created_date` |

| 변경 | 결과 | 할 일 |
| --- | --- | --- |
| 위 컬럼의 타입 변경, 삭제, 테이블 삭제 | 마이그레이션 실패 | 같은 마이그레이션에서 view를 `DROP` 후 다시 생성 |
| 컬럼·테이블 이름 변경, 컬럼 추가 | 영향 없음 | 없음 |
| 값의 의미 변경 (`role`, `reading_status` 값, `ended_at IS NULL` = 진행 중 규칙 등) | 오류 없이 지표가 틀어짐 | view SQL도 함께 수정 |

view를 다시 만들 때는 다음 순서를 따릅니다.

```sql
-- 1. 의존하는 view부터 삭제 (user_facts가 focus_sessions를 참조)
DROP VIEW analytics.user_facts;
DROP VIEW analytics.focus_sessions;

-- 2. 원래 변경
ALTER TABLE focuses ALTER COLUMN duration_sec TYPE BIGINT;

-- 3. 가장 최근 정의를 복사해 역순으로 다시 생성
CREATE VIEW analytics.focus_sessions AS ...;
CREATE VIEW analytics.user_facts AS ...;
```

- `DROP ... CASCADE`는 사용하지 않습니다. 의존하는 view가 조용히 함께 삭제됩니다.
- view 정의는 `analytics` view를 마지막으로 만든 마이그레이션에서 복사합니다.
- 마이그레이션에 `GRANT`를 넣지 않습니다. 분석 계정(`metabase_ro`)은 운영 DB에만 있고, 새 view 권한은 DB의 기본 권한 설정으로 부여됩니다.
  - Flyway는 별도 계정 없이 애플리케이션 DB 계정(`spring.datasource.username`)으로 실행되므로, 기본 권한도 이 계정 기준으로 설정되어 있어야 합니다. PostgreSQL 기본 권한은 지정한 계정이 만든 객체에만 적용됩니다.

    ```sql
    ALTER DEFAULT PRIVILEGES FOR ROLE <애플리케이션 DB 계정> IN SCHEMA analytics GRANT SELECT ON TABLES TO metabase_ro;
    ```

  - 설정 확인: 아래 결과에 `<애플리케이션 DB 계정>` 행이 있고 권한에 `metabase_ro=r`이 포함되어야 합니다.

    ```sql
    SELECT pg_get_userbyid(defaclrole) AS owner, defaclacl
    FROM pg_default_acl
    WHERE defaclnamespace = 'analytics'::regnamespace;
    ```

  - 배포 후 `metabase_ro`로 `SELECT 1 FROM analytics.user_facts LIMIT 1;`을 실행해 권한이 유지되는지 확인합니다.

## PR 전 검증

먼저 작업 브랜치를 대상 브랜치의 최신 상태로 갱신합니다. 그다음 대상 브랜치를 인자로 전달해 마이그레이션을 검증합니다.

```bash
./scripts/validate-flyway-migrations.sh origin/develop-demo
./gradlew clean build
```

검증 스크립트는 다음 조건을 확인합니다.

- 신규 파일이 날짜·시간 버전 형식을 따르는지
- 날짜와 시간이 실제로 유효한지
- 버전이 중복되지 않았는지
- 기존 마이그레이션이 변경 또는 삭제되지 않았는지
- 신규 버전이 대상 브랜치의 최신 버전보다 큰지

오래된 작업 브랜치의 버전이 대상 브랜치의 최신 버전보다 낮다면, 아직 공유 환경에 적용되지 않았는지 확인한 뒤 현재 UTC 시각으로 파일명을 다시 생성합니다. 공유 환경에 적용된 파일은 이름을 바꾸지 않고 새 마이그레이션으로 보완합니다.

GitHub Actions에서도 Pull Request 대상 커밋을 기준으로 같은 검증을 실행합니다.

## 실패 대응

- 파일명 오류: `VyyyyMMdd_HHmmss__snake_case_description.sql` 형식으로 수정합니다.
- 중복 또는 낮은 버전: 대상 브랜치를 최신화한 뒤 현재 UTC 시각으로 버전을 다시 생성합니다.
- 기존 파일 변경: 변경을 되돌리고 새 마이그레이션으로 작성합니다.
- 적용 실패: 실패 원인을 수정한 새 마이그레이션으로 roll-forward 합니다. 공유 DB의 `flyway_schema_history`를 임의로 수정하지 않습니다.
