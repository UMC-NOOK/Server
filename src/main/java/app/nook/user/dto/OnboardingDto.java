package app.nook.user.dto;

import app.nook.user.validation.NickName;
import jakarta.validation.constraints.*;
import lombok.Getter;
import lombok.Setter;
import java.time.LocalDateTime;
import java.util.List;

public class OnboardingDto {

    @Getter
    @Setter
    public static class CompleteRequest {
        @Min(1) @Max(9999)
        private short goal;

        @NotNull(message = NickName.EMPTY_MESSAGE) @NickName
        private String nickname;

        @NotEmpty @Size(min = 1, max = 2)
        private List<String> categories;

        @Size(max = 512)
        private String profileImageKey;
    }

    public record CompleteResponse(
            boolean onboardingCompleted,
            String preferredCategory,
            LocalDateTime completedAt
    ) {}

    public record StatusResponse(
            boolean needsOnboarding,
            LocalDateTime completedAt
    ) {}

    public record GoalUpdateRequest(
            @Min(1) @Max(9999) short goal
    ) {}

    public record GoalUpdateResponse(
            short goal
    ) {}

    public record GoalResponse(
            short goal,
            int remainingCount,
            int progressPercent
    ) {}
}
