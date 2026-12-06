package app.nook.focus.converter;

import app.nook.focus.domain.Focus;
import app.nook.focus.dto.FocusResponseDto;
import app.nook.library.util.FocusTimeUtil;

import java.time.Duration;
import java.time.LocalDateTime;

public class FocusConverter {

    public static FocusResponseDto.FocusStart toFocusStartResponse(Focus focus) {
        return new FocusResponseDto.FocusStart(
                focus.getId(),
                focus.getLibrary().getBook().getId(),
                focus.getLibrary().getBook().getTitle(),
                focus.getLibrary().getBook().getAuthor(),
                focus.getStartedAt()
        );
    }

    public static FocusResponseDto.FocusEnd toFocusEndResponse(
            Focus originalFocus,
            LocalDateTime startedAt,
            LocalDateTime endedAt,
            Integer durationSec,
            FocusResponseDto.EndOutcome outcome
    ) {
        return new FocusResponseDto.FocusEnd(
                originalFocus.getId(),
                originalFocus.getLibrary().getBook().getId(),
                startedAt,
                endedAt,
                durationSec,
                durationSec == null ? null : FocusTimeUtil.formatFocusTime(durationSec),
                toNullablePage(originalFocus.getLibrary().getPage()),
                originalFocus.getLibrary().getFocusSec(),
                originalFocus.getLibrary().getReadingStatus().name(),
                outcome
        );
    }

    public static FocusResponseDto.ActiveFocus toActiveFocus(Focus focus, LocalDateTime now) {
        return new FocusResponseDto.ActiveFocus(
                focus.getId(),
                focus.getLibrary().getBook().getId(),
                focus.getLibrary().getBook().getTitle(),
                focus.getLibrary().getBook().getAuthor(),
                focus.getStartedAt(),
                Math.max(0L, Duration.between(focus.getStartedAt(), now).getSeconds()),
                focus.isExpiredAt(now)
        );
    }

    private static Integer toNullablePage(int page) {
        return page == 0 ? null : page;
    }

    public static FocusResponseDto.RecentFocusItem toRecentFocusItem(Focus focus, String coverImageUrl) {
        return new FocusResponseDto.RecentFocusItem(
                focus.getId(),
                focus.getLibrary().getBook().getId(),
                focus.getLibrary().getBook().getTitle(),
                focus.getLibrary().getBook().getAuthor(),
                coverImageUrl,
                focus.getStartedAt(),
                focus.getEndedAt(),
                FocusTimeUtil.formatFocusTime(focus.getDurationSec() == null ? 0 : focus.getDurationSec())
        );
    }
}
