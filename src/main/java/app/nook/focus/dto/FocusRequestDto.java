package app.nook.focus.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import java.util.UUID;

public class FocusRequestDto {

    public record FocusStart (
            @NotNull @Positive Long bookId
    ) {}

    public record FocusResume(
            @NotNull @Positive Long focusId,
            @NotNull @Positive Integer expectedVersion
    ) {}

    public record FocusPause(
            @NotNull UUID runSessionId,
            @NotNull @Positive Integer expectedVersion,
            @NotNull Boolean isPaused
    ) {}

    public enum EndMode {
        CURRENT_RUN,
        RECOVERY
    }

    // mode가 없으면 진행 권한을 모르는 구 클라이언트의 요청이다.
    public record FocusEnd(
            @NotNull @Positive Long focusId,
            @Positive Integer page,
            Boolean isFinished,
            @PositiveOrZero Integer durationSec,
            EndMode mode,
            UUID runSessionId,
            @Positive Integer expectedVersion
    ) {
        @JsonIgnore
        @AssertTrue(message = "종료 방식(mode)에 필요한 값이 없습니다.")
        public boolean isModeFieldsPresent() {
            if (mode == null) {
                return isFinished != null;
            }
            return switch (mode) {
                case CURRENT_RUN -> isFinished != null && runSessionId != null && expectedVersion != null;
                case RECOVERY -> expectedVersion != null;
            };
        }
    }
}
