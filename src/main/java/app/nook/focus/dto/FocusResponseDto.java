package app.nook.focus.dto;

import app.nook.global.dto.CursorResponse;
import app.nook.library.domain.enums.ReadingStatus;

import java.time.LocalDateTime;

public class FocusResponseDto {

    public record FocusStart(
            Long focusId,
            Long bookId,
            String bookTitle,
            String author,
            LocalDateTime startedAt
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
    public record ActiveFocusResponse(
            ActiveFocus activeFocus
    ) {}

    public record ActiveFocus(
            Long focusId,
            Long bookId,
            String bookTitle,
            String author,
            LocalDateTime startedAt,
            Long elapsedSec,
            Boolean expired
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
