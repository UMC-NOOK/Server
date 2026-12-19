package app.nook.focus.service;

import app.nook.focus.converter.FocusConverter;
import app.nook.focus.domain.Focus;
import app.nook.focus.dto.FocusRequestDto;
import app.nook.focus.dto.FocusResponseDto;
import app.nook.focus.exception.FocusErrorCode;
import app.nook.focus.repository.FocusRepository;
import app.nook.global.exception.CustomException;
import app.nook.global.response.AuthErrorCode;
import app.nook.library.domain.Library;
import app.nook.library.domain.enums.ReadingStatus;
import app.nook.library.event.LibraryCacheInvalidateEvent;
import app.nook.library.repository.LibraryRepository;
import app.nook.timeline.event.FocusTimelineAppendEvent;
import app.nook.timeline.domain.enums.TimelineType;
import app.nook.timeline.repository.TimelineRepository;
import app.nook.timeline.service.TimelineCommandService;
import app.nook.user.domain.User;
import app.nook.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional
public class FocusService {

    private final FocusRepository focusRepository;
    private final TimelineRepository timelineRepository;
    private final TimelineCommandService timelineCommandService;
    private final LibraryRepository libraryRepository;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final FocusCompletionSegmenter focusCompletionSegmenter;

    public FocusResponseDto.FocusRun startFocus(User user, FocusRequestDto.FocusStart request) {
        // 포커스가 없는 최초 시작도 사용자 단위로 직렬화한다.
        userRepository.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new CustomException(AuthErrorCode.USER_NOT_FOUND));

        LocalDateTime startedAt = now();

        // 1. 진행 중인 포커스가 12시간 미만이면 거절하고, 이상이면 기록 없이 닫는다
        List<Long> inProgressIds = focusRepository.findInProgressIdsByUserId(user.getId());
        if (!inProgressIds.isEmpty()) {
            abandonIfExpired(user.getId(), inProgressIds.get(0), startedAt);
        }

        // 2. 내 서재 책인지 확인
        Library library = libraryRepository.findByUserIdAndBookId(user.getId(), request.bookId())
                .orElseThrow(() -> new CustomException(FocusErrorCode.LIBRARY_NOT_FOUND));

        Focus focus = Focus.builder()
                .library(library)
                .startedAt(startedAt)
                .endedAt(null)
                .durationSec(0)
                .build();
        focus.issueRunSession();

        Focus savedFocus = focusRepository.save(focus);

        if (library.getReadingStatus() == ReadingStatus.BEFORE) {
            library.updateStatus(ReadingStatus.READING, startedAt.toLocalDate());
            timelineCommandService.appendStatusChanged(library, startedAt);
        }

        return FocusConverter.toFocusRun(savedFocus, startedAt);
    }

    private void abandonIfExpired(Long userId, Long focusId, LocalDateTime now) {
        // end와 같은 서재 → 포커스 순서로 잠근 뒤 상태를 다시 확인한다.
        Focus focus = getOwnedFocusForUpdate(userId, focusId);
        if (!focus.isInProgress()) {
            return;
        }
        if (!focus.isExpiredAt(now)) {
            throw new CustomException(FocusErrorCode.FOCUS_ALREADY_IN_PROGRESS);
        }
        focus.abandon(now);
        eventPublisher.publishEvent(LibraryCacheInvalidateEvent.monthly(
                userId, Set.of(YearMonth.from(focus.getStartedAt()))));
    }

    public FocusResponseDto.FocusRun resumeFocus(Long userId, FocusRequestDto.FocusResume request) {
        Focus focus = getOwnedFocusForUpdate(userId, request.focusId());
        LocalDateTime now = now();
        validateInProgress(focus);
        validateVersion(focus, request.expectedVersion());
        validateNotExpired(focus, now);

        focus.resume(now);
        return FocusConverter.toFocusRun(focus, now);
    }

    // 종료 시트를 열어야 종료할 수 있으므로 12시간이 지났어도 현재 진행 기기에는 허용한다.
    public FocusResponseDto.FocusRun changePause(Long userId, Long focusId, FocusRequestDto.FocusPause request) {
        Focus focus = getOwnedFocusForUpdate(userId, focusId);
        LocalDateTime now = now();
        validateInProgress(focus);
        validateRunSession(focus, request.runSessionId());
        validateVersion(focus, request.expectedVersion());

        focus.changePause(request.isPaused(), now);
        return FocusConverter.toFocusRun(focus, now);
    }

    public void deleteFocus(Long userId, Long focusId) {
        Focus focus = getOwnedFocusForUpdate(userId, focusId);
        if (focus.getEndedAt() == null) {
            throw new CustomException(FocusErrorCode.FOCUS_NOT_ENDED);
        }

        Library library = focus.getLibrary();
        List<Focus> session = focusRepository.findByLibraryAndSessionIdOrderByIdAsc(library, focus.getSessionId());
        long totalSeconds = session.stream().mapToLong(Focus::getDurationSec).sum();
        Set<YearMonth> affectedMonths = new LinkedHashSet<>();
        session.forEach(segment -> affectedMonths.add(YearMonth.from(segment.getFocusDate())));

        library.removeFocus(totalSeconds);
        timelineRepository.deleteByLibraryAndTypeAndTargetIdIn(
                library, TimelineType.FOCUS, session.stream().map(Focus::getId).toList());
        focusRepository.deleteAll(session);
        eventPublisher.publishEvent(LibraryCacheInvalidateEvent.monthly(userId, affectedMonths));
    }

    private Focus getOwnedFocusForUpdate(Long userId, Long focusId) {
        Long libraryId = focusRepository.findLibraryIdById(focusId)
                .orElseThrow(() -> new CustomException(FocusErrorCode.FOCUS_NOT_FOUND));
        // 종료·삭제·타임라인 생성은 서재를 먼저 잠가 같은 세션을 직렬 처리한다.
        libraryRepository.findByIdAndUserIdForUpdate(libraryId, userId)
                .orElseThrow(() -> new CustomException(FocusErrorCode.FOCUS_NOT_FOUND));
        return focusRepository.findByIdAndLibraryUserIdForUpdate(focusId, userId)
                .orElseThrow(() -> new CustomException(FocusErrorCode.FOCUS_NOT_FOUND));
    }

    public FocusResponseDto.FocusEnd endFocus(Long userId, FocusRequestDto.FocusEnd request) {

        Focus focus = getOwnedFocusForUpdate(userId, request.focusId());

        if (focus.getAbandonedAt() != null) {
            return FocusConverter.toFocusEndResponse(
                    focus, focus.getStartedAt(), null, null, FocusResponseDto.EndOutcome.ABANDONED);
        }
        if (focus.getEndedAt() != null) {
            List<Focus> session = focusRepository.findByLibraryAndSessionIdOrderByIdAsc(
                    focus.getLibrary(), focus.getSessionId());
            return FocusConverter.toFocusEndResponse(
                    focus,
                    session.get(0).getStartedAt(),
                    session.get(session.size() - 1).getEndedAt(),
                    session.stream().mapToInt(Focus::getDurationSec).sum(),
                    FocusResponseDto.EndOutcome.ALREADY_ENDED
            );
        }

        LocalDateTime now = now();
        validateEndPermission(focus, request, now);

        // 안내창의 [여기서 종료]는 페이지와 완독을 입력받지 않으므로 서재의 기존 값을 유지한다.
        boolean recovery = request.mode() == FocusRequestDto.EndMode.RECOVERY;
        Integer page = recovery ? null : request.page();
        boolean finished = !recovery && Boolean.TRUE.equals(request.isFinished());

        LocalDateTime endedAt = resolveEndedAt(focus, request, now);
        List<FocusCompletionSegmenter.CompletedFocusSegment> segments =
                focusCompletionSegmenter.split(focus.getStartedAt(), endedAt);
        if (segments.isEmpty()) {
            throw new IllegalStateException("Focus end time precedes start time");
        }

        LocalDateTime normalizedStartedAt = segments.get(0).startedAt();
        LocalDateTime normalizedEndedAt = segments.get(segments.size() - 1).endedAt();
        int totalDurationSec = Math.toIntExact(segments.stream()
                .mapToLong(FocusCompletionSegmenter.CompletedFocusSegment::durationSec)
                .sum());
        Set<YearMonth> affectedYearMonths = new LinkedHashSet<>();
        YearMonth finalAffectedMonth = normalizedStartedAt.equals(normalizedEndedAt)
                ? YearMonth.from(normalizedStartedAt)
                : YearMonth.from(normalizedEndedAt.minusNanos(1));
        for (YearMonth month = YearMonth.from(normalizedStartedAt);
             !month.isAfter(finalAffectedMonth);
             month = month.plusMonths(1)) {
            affectedYearMonths.add(month);
        }

        Library library = focus.getLibrary();
        List<Focus> completedFocuses = new ArrayList<>(segments.size());
        for (int index = 0; index < segments.size(); index++) {
            FocusCompletionSegmenter.CompletedFocusSegment segment = segments.get(index);
            Integer endPage = index == segments.size() - 1 ? page : null;
            if (index == 0) {
                focus.completeSegment(segment.startedAt(), segment.endedAt(), endPage);
                completedFocuses.add(focus);
            } else {
                completedFocuses.add(Focus.builder()
                        .library(library)
                        .sessionId(focus.getSessionId())
                        .startedAt(segment.startedAt())
                        .endedAt(segment.endedAt())
                        .durationSec(Math.toIntExact(segment.durationSec()))
                        .endPage(endPage)
                        .build());
            }
        }

        library.recordFocus(totalDurationSec);
        if (page != null) {
            library.recordPage(page);
        }

        ReadingStatus beforeStatus = library.getReadingStatus();
        if (finished) {
            library.updateStatus(ReadingStatus.FINISHED, normalizedEndedAt.toLocalDate());
        } else if (library.getReadingStatus() == ReadingStatus.BEFORE) {
            library.updateStatus(ReadingStatus.READING, normalizedEndedAt.toLocalDate());
        }

        if (library.getReadingStatus() != beforeStatus) {
            timelineCommandService.appendStatusChanged(library, normalizedEndedAt);
        }

        List<Focus> savedFocuses = focusRepository.saveAllAndFlush(completedFocuses);
        for (Focus savedFocus : savedFocuses) {
            if (savedFocus.getId() == null) {
                throw new IllegalStateException("Completed Focus ID must be generated before Timeline creation");
            }
        }
        eventPublisher.publishEvent(new FocusTimelineAppendEvent(savedFocuses.stream()
                .map(Focus::getId)
                .toList()));

        eventPublisher.publishEvent(finished
                ? LibraryCacheInvalidateEvent.monthlyAndOnboardingGoal(userId, affectedYearMonths)
                : LibraryCacheInvalidateEvent.monthly(userId, affectedYearMonths));

        return FocusConverter.toFocusEndResponse(
                focus,
                normalizedStartedAt,
                normalizedEndedAt,
                totalDurationSec,
                FocusResponseDto.EndOutcome.COMPLETED
        );
    }

    private void validateEndPermission(Focus focus, FocusRequestDto.FocusEnd request, LocalDateTime now) {
        if (request.mode() == null) {
            // 구 클라이언트는 진행 권한을 모르므로 이어 읽거나 일시정지한 적 없는 포커스만 종료할 수 있다.
            if (focus.getStateVersion() != 1) {
                throw new CustomException(FocusErrorCode.FOCUS_RUN_REPLACED);
            }
            return;
        }
        if (request.mode() == FocusRequestDto.EndMode.CURRENT_RUN) {
            validateRunSession(focus, request.runSessionId());
        }
        validateVersion(focus, request.expectedVersion());
        if (request.mode() == FocusRequestDto.EndMode.RECOVERY) {
            validateNotExpired(focus, now);
        }
    }

    private void validateInProgress(Focus focus) {
        if (!focus.isInProgress()) {
            throw new CustomException(FocusErrorCode.FOCUS_STATE_CHANGED);
        }
    }

    private void validateRunSession(Focus focus, UUID runSessionId) {
        if (!runSessionId.equals(focus.getRunSessionId())) {
            throw new CustomException(FocusErrorCode.FOCUS_RUN_REPLACED);
        }
    }

    private void validateVersion(Focus focus, Integer expectedVersion) {
        if (!focus.getStateVersion().equals(expectedVersion)) {
            throw new CustomException(FocusErrorCode.FOCUS_STATE_CHANGED);
        }
    }

    private void validateNotExpired(Focus focus, LocalDateTime now) {
        if (focus.isExpiredAt(now)) {
            throw new CustomException(FocusErrorCode.FOCUS_EXPIRED);
        }
    }

    // 일시정지한 시간을 뺀 만큼 시작 시각부터 이어서 기록한다.
    // 구 클라이언트는 서버에 일시정지를 알리지 않으므로 보낸 타이머 값을 [0, 서버 경과 시간]으로 보정해 쓴다.
    private LocalDateTime resolveEndedAt(Focus focus, FocusRequestDto.FocusEnd request, LocalDateTime now) {
        LocalDateTime startedAt = focus.getStartedAt().truncatedTo(ChronoUnit.SECONDS);
        if (request.mode() != null) {
            return startedAt.plusSeconds(focus.readingSecondsAt(now));
        }
        if (request.durationSec() == null) {
            return now;
        }
        LocalDateTime requestedEndedAt = startedAt.plusSeconds(request.durationSec());
        return requestedEndedAt.isBefore(now) ? requestedEndedAt : now;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
    }
}
