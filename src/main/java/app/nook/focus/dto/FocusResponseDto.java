package app.nook.focus.dto;

import app.nook.global.dto.CursorResponse;
import app.nook.library.domain.enums.ReadingStatus;

import java.time.LocalDateTime;
import java.util.UUID;

public class FocusResponseDto {

    // 시작·이어서 읽기·일시정지 응답. 진행 권한(runSessionId)은 이 응답으로만 내려간다.
    public record FocusRun(
            Long focusId,
            Long bookId,
            String bookTitle,
            String author,
            LocalDateTime startedAt,
            Long elapsedSec,
            Boolean expired,
            Long readingElapsedSec,
            Boolean isPaused,
            Integer stateVersion,
            UUID runSessionId
    ) {}

    public record FocusEnd(
            Long focusId,
            Long bookId,
            LocalDateTime startedAt,
            LocalDateTime endedAt,
            Integer durationSec,
            String durationText,
            Integer page,
            Long totalFocusSec,
            String readingStatus,
            EndOutcome outcome
    ) {}

    public enum EndOutcome {
        COMPLETED,
        ALREADY_ENDED,
        ABANDONED
    }

    // ApiResponse는 null result를 생략하므로 진행 중 포커스가 없을 때도 감싸서 반환한다.
    // runtimeVersion은 클라이언트가 진행 권한·일시정지를 지원하는 응답인지 확인하는 값이다.
    public record ActiveFocusResponse(
            Integer runtimeVersion,
            ActiveFocus activeFocus
    ) {
        private static final int RUNTIME_VERSION = 1;

        public ActiveFocusResponse(ActiveFocus activeFocus) {
            this(RUNTIME_VERSION, activeFocus);
        }
    }

    public record ActiveFocus(
            Long focusId,
            Long bookId,
            String bookTitle,
            String author,
            LocalDateTime startedAt,
            Long elapsedSec,
            Boolean expired,
            Long readingElapsedSec,
            Boolean isPaused,
            Integer stateVersion,
            Boolean canContinue
    ) {}

    public record RecentFocusItem(
            Long focusId,
            Long bookId,
            String bookTitle,
            String author,
            String coverImageUrl,
            LocalDateTime startedAt,
            LocalDateTime endedAt,
            String durationText
    ) {}

    public record HomeResponse(
            String todayFocusTime,
            ReadingStatus readingStatus,
            CursorResponse<HomeBookItem, Long> books
    ) {}

    public record HomeBookItem(
            Long bookId,
            String title,
            String author,
            String coverUrl,
            String todayFocusTime
    ) {}
}
