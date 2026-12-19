package app.nook.focus.service;

import app.nook.book.domain.Book;
import app.nook.focus.domain.Focus;
import app.nook.focus.dto.FocusRequestDto;
import app.nook.focus.dto.FocusResponseDto;
import app.nook.focus.exception.FocusErrorCode;
import app.nook.focus.repository.FocusRepository;
import app.nook.global.exception.CustomException;
import app.nook.global.fixture.FocusFixture;
import app.nook.global.fixture.LibraryFixture;
import app.nook.global.fixture.UserFixture;
import app.nook.global.response.AuthErrorCode;
import app.nook.library.domain.Library;
import app.nook.library.domain.enums.ReadingStatus;
import app.nook.library.event.LibraryCacheInvalidateEvent;
import app.nook.library.repository.LibraryRepository;
import app.nook.timeline.event.FocusTimelineAppendEvent;
import app.nook.timeline.repository.TimelineRepository;
import app.nook.timeline.service.TimelineCommandService;
import app.nook.timeline.domain.enums.TimelineType;
import app.nook.user.domain.User;
import app.nook.user.repository.UserRepository;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
@DisplayName("FocusService 테스트")
class FocusServiceTest {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Mock
    private FocusRepository focusRepository;
    @Mock
    private TimelineRepository timelineRepository;
    @Mock
    private TimelineCommandService timelineCommandService;
    @Mock
    private LibraryRepository libraryRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private ApplicationEventPublisher eventPublisher;

    private User user;
    private Library library;

    @BeforeEach
    void setUp() {
        user = UserFixture.user();
        Book book = FocusFixture.book();
        library = LibraryFixture.library(user, book);
    }

    @Nested
    @DisplayName("포커스 시작")
    class StartFocus {

        @BeforeEach
        void stubUserLock() {
            given(userRepository.findByIdForUpdate(user.getId())).willReturn(Optional.of(user));
        }

        @Test
        @DisplayName("고정 Clock의 현재 시각을 초 단위로 절삭하고 BEFORE 상태 날짜를 맞춘다")
        void truncatesClockAndUsesNormalizedStartDate() {
            LocalDateTime now = LocalDateTime.of(2026, 8, 1, 23, 59, 59, 987_000_000);
            FocusService service = serviceAt(now);
            FocusRequestDto.FocusStart request = new FocusRequestDto.FocusStart(library.getBook().getId());
            given(focusRepository.findInProgressIdsByUserId(user.getId())).willReturn(List.of());
            given(libraryRepository.findByUserIdAndBookId(user.getId(), library.getBook().getId()))
                    .willReturn(Optional.of(library));
            given(focusRepository.save(any(Focus.class))).willAnswer(invocation -> {
                Focus saved = invocation.getArgument(0);
                ReflectionTestUtils.setField(saved, "id", 101L);
                return saved;
            });

            FocusResponseDto.FocusRun result = service.startFocus(user, request);

            InOrder inOrder = inOrder(userRepository, focusRepository);
            inOrder.verify(userRepository).findByIdForUpdate(user.getId());
            inOrder.verify(focusRepository).findInProgressIdsByUserId(user.getId());
            inOrder.verify(focusRepository).save(any(Focus.class));

            assertThat(result.focusId()).isEqualTo(101L);
            assertThat(result.bookId()).isEqualTo(library.getBook().getId());
            assertThat(result.bookTitle()).isEqualTo(library.getBook().getTitle());
            assertThat(result.author()).isEqualTo(library.getBook().getAuthor());
            assertThat(result.startedAt()).isEqualTo(LocalDateTime.of(2026, 8, 1, 23, 59, 59));
            assertThat(result.elapsedSec()).isZero();
            assertThat(result.readingElapsedSec()).isZero();
            assertThat(result.expired()).isFalse();
            assertThat(result.isPaused()).isFalse();
            assertThat(result.stateVersion()).isEqualTo(1);
            assertThat(result.runSessionId()).isNotNull();
            assertThat(library.getReadingStatus()).isEqualTo(ReadingStatus.READING);
            assertThat(library.getStartedAt()).isEqualTo(LocalDate.of(2026, 8, 1));
            verify(timelineCommandService).appendStatusChanged(library, result.startedAt());
        }

        @ParameterizedTest
        @EnumSource(value = ReadingStatus.class, names = {"READING", "FINISHED"})
        @DisplayName("시작 시 상태가 그대로면 상태 변경 이력을 추가하지 않는다")
        void doesNotAppendStatusWhenStartingUnchanged(ReadingStatus status) {
            ReflectionTestUtils.setField(library, "readingStatus", status);
            given(libraryRepository.findByUserIdAndBookId(user.getId(), library.getBook().getId()))
                    .willReturn(Optional.of(library));
            given(focusRepository.save(any(Focus.class))).willAnswer(invocation -> {
                Focus saved = invocation.getArgument(0);
                ReflectionTestUtils.setField(saved, "id", 101L);
                return saved;
            });

            serviceAt(LocalDateTime.of(2026, 8, 1, 10, 0))
                    .startFocus(user, new FocusRequestDto.FocusStart(library.getBook().getId()));

            assertThat(library.getReadingStatus()).isEqualTo(status);
            verifyNoInteractions(timelineCommandService);
        }

        @Test
        @DisplayName("12시간 미만 진행 중인 포커스가 있으면 거절한다")
        void rejectsExistingActiveFocus() {
            Focus active = activeFocus(LocalDateTime.of(2026, 8, 1, 10, 0));
            given(focusRepository.findInProgressIdsByUserId(user.getId())).willReturn(List.of(active.getId()));
            stubOwnedFocus(active);

            assertThatThrownBy(() -> serviceAt(LocalDateTime.of(2026, 8, 1, 21, 59, 59))
                    .startFocus(user, new FocusRequestDto.FocusStart(library.getBook().getId())))
                    .isInstanceOf(CustomException.class)
                    .extracting("errorCode")
                    .isEqualTo(FocusErrorCode.FOCUS_ALREADY_IN_PROGRESS);
            assertThat(active.getAbandonedAt()).isNull();
            verify(focusRepository, never()).save(any(Focus.class));
            verifyNoInteractions(eventPublisher);
        }

        @Test
        @DisplayName("12시간 이상 진행 중인 포커스는 서재·포커스를 잠근 뒤 비정상 종료하고 새로 시작한다")
        void abandonsExpiredFocusAndStarts() {
            LocalDateTime now = LocalDateTime.of(2026, 8, 1, 22, 0);
            Focus expired = activeFocus(LocalDateTime.of(2026, 8, 1, 10, 0));
            given(focusRepository.findInProgressIdsByUserId(user.getId())).willReturn(List.of(expired.getId()));
            stubOwnedFocus(expired);
            given(libraryRepository.findByUserIdAndBookId(user.getId(), library.getBook().getId()))
                    .willReturn(Optional.of(library));
            given(focusRepository.save(any(Focus.class))).willAnswer(invocation -> {
                Focus saved = invocation.getArgument(0);
                ReflectionTestUtils.setField(saved, "id", 101L);
                return saved;
            });

            FocusResponseDto.FocusRun result = serviceAt(now)
                    .startFocus(user, new FocusRequestDto.FocusStart(library.getBook().getId()));

            InOrder inOrder = inOrder(userRepository, libraryRepository, focusRepository);
            inOrder.verify(userRepository).findByIdForUpdate(user.getId());
            inOrder.verify(libraryRepository).findByIdAndUserIdForUpdate(library.getId(), user.getId());
            inOrder.verify(focusRepository).findByIdAndLibraryUserIdForUpdate(expired.getId(), user.getId());
            inOrder.verify(focusRepository).save(any(Focus.class));
            assertThat(result.focusId()).isEqualTo(101L);
            assertThat(expired.getAbandonedAt()).isEqualTo(now);
            assertThat(expired.getEndedAt()).isNull();
            assertThat(expired.getDurationSec()).isZero();
            assertThat(library.getFocusSec()).isZero();
            verifyMonthlyEvent(Set.of(YearMonth.of(2026, 8)), false);
        }

        @Test
        @DisplayName("잠금 후 다시 보니 이미 종료된 후보는 건드리지 않고 시작한다")
        void skipsCandidateEndedBeforeLock() {
            Focus completed = FocusFixture.completedFocus(library);
            given(focusRepository.findInProgressIdsByUserId(user.getId())).willReturn(List.of(completed.getId()));
            stubOwnedFocus(completed);
            given(libraryRepository.findByUserIdAndBookId(user.getId(), library.getBook().getId()))
                    .willReturn(Optional.of(library));
            given(focusRepository.save(any(Focus.class))).willAnswer(invocation -> invocation.getArgument(0));

            serviceAt(LocalDateTime.of(2026, 8, 1, 22, 0))
                    .startFocus(user, new FocusRequestDto.FocusStart(library.getBook().getId()));

            assertThat(completed.getAbandonedAt()).isNull();
            verify(focusRepository).save(any(Focus.class));
            verifyNoInteractions(eventPublisher);
        }

        @Test
        @DisplayName("잠글 사용자가 없으면 포커스를 조회하거나 생성하지 않는다")
        void rejectsMissingUser() {
            given(userRepository.findByIdForUpdate(user.getId())).willReturn(Optional.empty());

            assertThatThrownBy(() -> serviceAt(LocalDateTime.of(2026, 8, 1, 11, 0))
                    .startFocus(user, new FocusRequestDto.FocusStart(library.getBook().getId())))
                    .isInstanceOf(CustomException.class)
                    .extracting("errorCode")
                    .isEqualTo(AuthErrorCode.USER_NOT_FOUND);
            verifyNoInteractions(focusRepository, libraryRepository);
        }

        @Test
        @DisplayName("소유한 서재가 없으면 거절한다")
        void rejectsMissingLibrary() {
            given(focusRepository.findInProgressIdsByUserId(user.getId())).willReturn(List.of());
            given(libraryRepository.findByUserIdAndBookId(user.getId(), library.getBook().getId()))
                    .willReturn(Optional.empty());

            assertThatThrownBy(() -> serviceAt(LocalDateTime.of(2026, 8, 1, 11, 0))
                    .startFocus(user, new FocusRequestDto.FocusStart(library.getBook().getId())))
                    .isInstanceOf(CustomException.class)
                    .extracting("errorCode")
                    .isEqualTo(FocusErrorCode.LIBRARY_NOT_FOUND);
        }
    }

    @Nested
    @DisplayName("포커스 종료")
    class EndFocus {

        @ParameterizedTest
        @CsvSource({
                "BEFORE, false, READING", "BEFORE, true, FINISHED",
                "READING, false, READING", "READING, true, FINISHED",
                "FINISHED, false, FINISHED", "FINISHED, true, FINISHED"
        })
        @DisplayName("종료 시 실제 상태가 변경될 때만 종료 시각으로 이력을 추가한다")
        void appendsStatusOnlyWhenChanged(ReadingStatus before, boolean finished, ReadingStatus after) {
            ReflectionTestUtils.setField(library, "readingStatus", before);
            Focus active = activeFocus(LocalDateTime.of(2026, 8, 1, 23, 0));
            stubOwnedAndGeneratedIds(active);

            FocusResponseDto.FocusEnd result = serviceAt(LocalDateTime.of(2026, 8, 2, 0, 30, 0, 987_000_000))
                    .endFocus(user.getId(), legacyEnd(active.getId(), null, finished, null));

            assertThat(library.getReadingStatus()).isEqualTo(after);
            if (before != after) {
                verify(timelineCommandService).appendStatusChanged(library, result.endedAt());
            } else {
                verifyNoInteractions(timelineCommandService);
            }
        }

        @Test
        @DisplayName("페이지를 생략하면 기존 페이지를 보존하고 최종 분할 행의 종료 페이지도 비워 둔다")
        void preservesExistingPageWhenPageIsOmitted() {
            ReflectionTestUtils.setField(library, "page", 72);
            Focus active = activeFocus(library, LocalDateTime.of(2026, 8, 1, 23, 0));
            stubOwnedAndGeneratedIds(active);

            FocusResponseDto.FocusEnd result = serviceAt(LocalDateTime.of(2026, 8, 2, 0, 30))
                    .endFocus(user.getId(), legacyEnd(active.getId(), null, false, null));

            List<Focus> rows = savedRows();
            assertThat(rows).hasSize(2);
            assertThat(rows.get(1).getEndPage()).isNull();
            assertThat(library.getPage()).isEqualTo(72);
            assertThat(result.page()).isEqualTo(72);
        }

        @Test
        @DisplayName("페이지 0 센티널은 응답에서 null로 변환한다")
        void mapsZeroPageSentinelToNull() {
            Focus active = activeFocus(LocalDateTime.of(2026, 8, 1, 10, 0));
            stubOwnedAndGeneratedIds(active);

            FocusResponseDto.FocusEnd result = serviceAt(LocalDateTime.of(2026, 8, 1, 10, 30))
                    .endFocus(user.getId(), legacyEnd(active.getId(), null, false, null));

            assertThat(result.page()).isNull();
        }

        @Test
        @DisplayName("같은 날 종료를 한 행과 한 월 이벤트로 저장한다")
        void completesSameDay() {
            Focus active = activeFocus(LocalDateTime.of(2026, 8, 1, 10, 0));
            stubOwnedAndGeneratedIds(active);

            FocusResponseDto.FocusEnd result = serviceAt(LocalDateTime.of(2026, 8, 1, 10, 30))
                    .endFocus(user.getId(), legacyEnd(active.getId(), 30, false, null));

            assertThat(result.durationSec()).isEqualTo(1800);
            assertThat(result.bookId()).isEqualTo(library.getBook().getId());
            assertThat(active.getDurationSec()).isEqualTo(1800);
            assertThat(active.getEndPage()).isEqualTo(30);
            verifyMonthlyEvent(Set.of(YearMonth.of(2026, 8)), false);
        }

        @Test
        @DisplayName("durationSec이 오면 시작 시각 + durationSec을 종료 시각으로 저장한다")
        void usesClientDurationAsEndTime() {
            Focus active = activeFocus(LocalDateTime.of(2026, 8, 1, 10, 0));
            stubOwnedAndGeneratedIds(active);

            FocusResponseDto.FocusEnd result = serviceAt(LocalDateTime.of(2026, 8, 1, 10, 30))
                    .endFocus(user.getId(), legacyEnd(active.getId(), 30, false, 1200));

            assertThat(result.endedAt()).isEqualTo(LocalDateTime.of(2026, 8, 1, 10, 20));
            assertThat(result.durationSec()).isEqualTo(1200);
            assertThat(result.totalFocusSec()).isEqualTo(1200L);
            assertThat(active.getDurationSec()).isEqualTo(1200);
        }

        @ParameterizedTest
        @CsvSource({"1800, 1800", "999999, 1800", "0, 0"})
        @DisplayName("durationSec은 0 이상 서버 경과 시간 이하로 보정한다")
        void clampsClientDurationToElapsed(int requested, int expected) {
            Focus active = activeFocus(LocalDateTime.of(2026, 8, 1, 10, 0));
            stubOwnedAndGeneratedIds(active);

            FocusResponseDto.FocusEnd result = serviceAt(LocalDateTime.of(2026, 8, 1, 10, 30, 0, 500_000_000))
                    .endFocus(user.getId(), legacyEnd(active.getId(), null, false, requested));

            assertThat(result.durationSec()).isEqualTo(expected);
            assertThat(result.endedAt()).isEqualTo(LocalDateTime.of(2026, 8, 1, 10, 0).plusSeconds(expected));
        }

        @Test
        @DisplayName("durationSec으로 계산한 종료 시각이 자정 이전이면 분할하지 않는다")
        void appliesClientDurationBeforeMidnightSplit() {
            Focus active = activeFocus(LocalDateTime.of(2026, 8, 1, 23, 0));
            stubOwnedAndGeneratedIds(active);

            FocusResponseDto.FocusEnd result = serviceAt(LocalDateTime.of(2026, 8, 2, 0, 30))
                    .endFocus(user.getId(), legacyEnd(active.getId(), 72, false, 3000));

            List<Focus> rows = savedRows();
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0).getEndPage()).isEqualTo(72);
            assertThat(result.endedAt()).isEqualTo(LocalDateTime.of(2026, 8, 1, 23, 50));
            verifyMonthlyEvent(Set.of(YearMonth.of(2026, 8)), false);
        }

        @Test
        @DisplayName("durationSec으로 계산한 종료 시각이 자정을 넘기면 그 시각 기준으로 분할한다")
        void splitsAtMidnightWithClientDuration() {
            Focus active = activeFocus(LocalDateTime.of(2026, 8, 1, 23, 0));
            stubOwnedAndGeneratedIds(active);

            FocusResponseDto.FocusEnd result = serviceAt(LocalDateTime.of(2026, 8, 2, 1, 0))
                    .endFocus(user.getId(), legacyEnd(active.getId(), null, false, 4200));

            List<Focus> rows = savedRows();
            assertThat(rows).extracting(Focus::getDurationSec).containsExactly(3600, 600);
            assertThat(result.endedAt()).isEqualTo(LocalDateTime.of(2026, 8, 2, 0, 10));
            assertThat(result.durationSec()).isEqualTo(4200);
        }

        @Test
        @DisplayName("23시부터 다음 날 00시 30분까지 원본과 새 행으로 나누고 aggregate를 반환한다")
        void splitsAcrossMidnightAndAppliesLibraryOnce() {
            Library trackedLibrary = spy(library);
            ReflectionTestUtils.setField(trackedLibrary, "readingStatus", ReadingStatus.BEFORE);
            Focus active = activeFocus(trackedLibrary, LocalDateTime.of(2026, 8, 1, 23, 0));
            stubOwnedAndGeneratedIds(active);

            FocusResponseDto.FocusEnd result = serviceAt(LocalDateTime.of(2026, 8, 2, 0, 30))
                    .endFocus(user.getId(), legacyEnd(active.getId(), 72, false, null));

            List<Focus> rows = savedRows();
            assertThat(rows).hasSize(2);
            assertThat(rows.get(0)).isSameAs(active);
            assertThat(rows).extracting(Focus::getSessionId).containsOnly(active.getSessionId());
            assertThat(rows.get(0).getDurationSec()).isEqualTo(3600);
            assertThat(rows.get(0).getEndPage()).isNull();
            assertThat(rows.get(1).getDurationSec()).isEqualTo(1800);
            assertThat(rows.get(1).getEndPage()).isEqualTo(72);
            assertThat(rows.get(1).getLibrary()).isSameAs(trackedLibrary);
            assertThat(result.focusId()).isEqualTo(active.getId());
            assertThat(result.startedAt()).isEqualTo(LocalDateTime.of(2026, 8, 1, 23, 0));
            assertThat(result.endedAt()).isEqualTo(LocalDateTime.of(2026, 8, 2, 0, 30));
            assertThat(result.durationSec()).isEqualTo(5400);
            assertThat(result.page()).isEqualTo(72);
            assertThat(result.totalFocusSec()).isEqualTo(5400L);
            assertThat(result.readingStatus()).isEqualTo("READING");
            assertThat(trackedLibrary.getStartedAt()).isEqualTo(LocalDate.of(2026, 8, 2));
            verify(trackedLibrary).recordFocus(5400);
            verify(trackedLibrary).recordPage(72);
            verify(trackedLibrary).updateStatus(ReadingStatus.READING, LocalDate.of(2026, 8, 2));
            verifyTimelineEvent(List.of(rows.get(0).getId(), rows.get(1).getId()));
        }

        @Test
        @DisplayName("월초 자정에 정확히 끝나면 새 달을 영향 월에서 제외한다")
        void excludesMonthAtExactEndBoundary() {
            Focus active = activeFocus(LocalDateTime.of(2026, 8, 31, 23, 0));
            stubOwnedAndGeneratedIds(active);

            serviceAt(LocalDateTime.of(2026, 9, 1, 0, 0))
                    .endFocus(user.getId(), legacyEnd(active.getId(), 20, false, null));

            assertThat(savedRows()).hasSize(1);
            verifyMonthlyEvent(Set.of(YearMonth.of(2026, 8)), false);
        }

        @Test
        @DisplayName("월 경계를 넘으면 시작 월과 종료 월을 모두 무효화한다")
        void includesBothCrossedMonths() {
            Focus active = activeFocus(LocalDateTime.of(2026, 8, 31, 23, 0));
            stubOwnedAndGeneratedIds(active);

            serviceAt(LocalDateTime.of(2026, 9, 1, 0, 30))
                    .endFocus(user.getId(), legacyEnd(active.getId(), 20, false, null));

            verifyMonthlyEvent(Set.of(YearMonth.of(2026, 8), YearMonth.of(2026, 9)), false);
        }

        @Test
        @DisplayName("완독은 종료 정규화 날짜와 월별·온보딩 결합 이벤트를 한 번 사용한다")
        void finishesWithCombinedEventOnce() {
            Focus active = activeFocus(LocalDateTime.of(2026, 8, 31, 23, 0));
            stubOwnedAndGeneratedIds(active);

            FocusResponseDto.FocusEnd result = serviceAt(LocalDateTime.of(2026, 9, 1, 0, 30))
                    .endFocus(user.getId(), legacyEnd(active.getId(), 120, true, null));

            assertThat(result.readingStatus()).isEqualTo("FINISHED");
            assertThat(library.getEndedAt()).isEqualTo(LocalDate.of(2026, 9, 1));
            verifyMonthlyEvent(Set.of(YearMonth.of(2026, 8), YearMonth.of(2026, 9)), true);
        }

        @Test
        @DisplayName("없는 포커스는 잠금 소유권 조회에서 숨긴다")
        void rejectsMissingFocus() {
            given(focusRepository.findLibraryIdById(100L)).willReturn(Optional.empty());

            assertThatThrownBy(() -> serviceAt(LocalDateTime.of(2026, 8, 1, 11, 0))
                    .endFocus(user.getId(), legacyEnd(100L, 10, false, null)))
                    .isInstanceOf(CustomException.class)
                    .extracting("errorCode")
                    .isEqualTo(FocusErrorCode.FOCUS_NOT_FOUND);
            verifyNoInteractions(eventPublisher);
        }

        @Test
        @DisplayName("이미 종료된 포커스는 변경 없이 같은 세션 합계를 ALREADY_ENDED로 반환한다")
        void returnsAlreadyEndedSessionAggregate() {
            Focus first = Focus.builder()
                    .library(library)
                    .startedAt(LocalDateTime.of(2026, 7, 31, 23, 0))
                    .endedAt(LocalDateTime.of(2026, 8, 1, 0, 0))
                    .durationSec(3_600)
                    .build();
            ReflectionTestUtils.setField(first, "id", 100L);
            Focus second = Focus.builder()
                    .library(library)
                    .sessionId(first.getSessionId())
                    .startedAt(LocalDateTime.of(2026, 8, 1, 0, 0))
                    .endedAt(LocalDateTime.of(2026, 8, 1, 0, 30))
                    .durationSec(1_800)
                    .build();
            ReflectionTestUtils.setField(second, "id", 101L);
            ReflectionTestUtils.setField(library, "page", 50);
            stubOwnedFocus(second);
            given(focusRepository.findByLibraryAndSessionIdOrderByIdAsc(library, first.getSessionId()))
                    .willReturn(List.of(first, second));

            FocusResponseDto.FocusEnd result = serviceAt(LocalDateTime.of(2026, 8, 1, 11, 0))
                    .endFocus(user.getId(), legacyEnd(101L, 99, true, 10));

            assertThat(result.outcome()).isEqualTo(FocusResponseDto.EndOutcome.ALREADY_ENDED);
            assertThat(result.focusId()).isEqualTo(101L);
            assertThat(result.startedAt()).isEqualTo(LocalDateTime.of(2026, 7, 31, 23, 0));
            assertThat(result.endedAt()).isEqualTo(LocalDateTime.of(2026, 8, 1, 0, 30));
            assertThat(result.durationSec()).isEqualTo(5_400);
            assertThat(result.durationText()).isEqualTo("01:30:00");
            assertThat(result.page()).isEqualTo(50);
            assertThat(result.readingStatus()).isEqualTo(library.getReadingStatus().name());
            verify(focusRepository, never()).saveAllAndFlush(any());
            verifyNoInteractions(eventPublisher, timelineCommandService);
        }

        @Test
        @DisplayName("비정상 종료된 포커스는 변경 없이 ABANDONED와 null 종료 정보를 반환한다")
        void returnsAbandonedWithoutChanges() {
            Focus abandoned = activeFocus(LocalDateTime.of(2026, 8, 1, 10, 0));
            abandoned.abandon(LocalDateTime.of(2026, 8, 1, 23, 0));
            stubOwnedFocus(abandoned);

            FocusResponseDto.FocusEnd result = serviceAt(LocalDateTime.of(2026, 8, 2, 11, 0))
                    .endFocus(user.getId(), legacyEnd(abandoned.getId(), 10, true, null));

            assertThat(result.outcome()).isEqualTo(FocusResponseDto.EndOutcome.ABANDONED);
            assertThat(result.startedAt()).isEqualTo(LocalDateTime.of(2026, 8, 1, 10, 0));
            assertThat(result.endedAt()).isNull();
            assertThat(result.durationSec()).isNull();
            assertThat(result.durationText()).isNull();
            assertThat(abandoned.getEndedAt()).isNull();
            assertThat(library.getReadingStatus()).isNotEqualTo(ReadingStatus.FINISHED);
            verify(focusRepository, never()).saveAllAndFlush(any());
            verifyNoInteractions(eventPublisher, timelineCommandService);
        }

        @Test
        @DisplayName("12시간이 지났어도 진행 중이면 정상 종료한다")
        void completesExpiredInProgressFocus() {
            Focus active = activeFocus(LocalDateTime.of(2026, 8, 1, 0, 0));
            stubOwnedAndGeneratedIds(active);

            FocusResponseDto.FocusEnd result = serviceAt(LocalDateTime.of(2026, 8, 1, 13, 0))
                    .endFocus(user.getId(), legacyEnd(active.getId(), null, false, null));

            assertThat(result.outcome()).isEqualTo(FocusResponseDto.EndOutcome.COMPLETED);
            assertThat(result.durationSec()).isEqualTo(13 * 3_600);
        }

        @Test
        @DisplayName("정규화 후 1초 미만이면 0초 Focus로 저장한다")
        void savesSubsecondAsZeroDuration() {
            LocalDateTime startedAt = LocalDateTime.of(2026, 9, 1, 0, 0, 0, 700_000_000);
            Focus active = activeFocus(startedAt);
            stubOwnedAndGeneratedIds(active);

            FocusResponseDto.FocusEnd result = serviceAt(LocalDateTime.of(2026, 9, 1, 0, 0, 0, 900_000_000))
                    .endFocus(user.getId(), legacyEnd(active.getId(), 99, false, null));

            assertThat(savedRows()).containsExactly(active);
            assertThat(active.getStartedAt()).isEqualTo(LocalDateTime.of(2026, 9, 1, 0, 0));
            assertThat(active.getEndedAt()).isEqualTo(LocalDateTime.of(2026, 9, 1, 0, 0));
            assertThat(active.getDurationSec()).isZero();
            assertThat(active.getEndPage()).isEqualTo(99);
            assertThat(result.durationSec()).isZero();
            assertThat(result.page()).isEqualTo(99);
            verifyMonthlyEvent(Set.of(YearMonth.of(2026, 9)), false);
            verifyTimelineEvent(List.of(active.getId()));
        }
    }

    @Nested
    @DisplayName("이어서 읽기")
    class ResumeFocus {

        @Test
        @DisplayName("새 진행 권한을 발급하고 시작 시각과 독서 시간은 유지한다")
        void issuesNewRunSession() {
            Focus active = runningFocus(LocalDateTime.of(2026, 8, 1, 10, 0));
            UUID previous = active.getRunSessionId();
            stubOwnedFocus(active);

            FocusResponseDto.FocusRun result = serviceAt(LocalDateTime.of(2026, 8, 1, 10, 20))
                    .resumeFocus(user.getId(), new FocusRequestDto.FocusResume(active.getId(), 1));

            assertThat(result.runSessionId()).isNotNull().isNotEqualTo(previous);
            assertThat(result.focusId()).isEqualTo(active.getId());
            assertThat(result.startedAt()).isEqualTo(LocalDateTime.of(2026, 8, 1, 10, 0));
            assertThat(result.readingElapsedSec()).isEqualTo(1200L);
            assertThat(result.stateVersion()).isEqualTo(2);
            verifyNoInteractions(eventPublisher);
        }

        @Test
        @DisplayName("일시정지 중이면 정지된 시간을 빼고 재개한다")
        void resumesPausedFocus() {
            Focus active = runningFocus(LocalDateTime.of(2026, 8, 1, 10, 0));
            active.changePause(true, LocalDateTime.of(2026, 8, 1, 10, 20));
            stubOwnedFocus(active);

            FocusResponseDto.FocusRun result = serviceAt(LocalDateTime.of(2026, 8, 1, 10, 30))
                    .resumeFocus(user.getId(), new FocusRequestDto.FocusResume(active.getId(), 2));

            assertThat(result.isPaused()).isFalse();
            assertThat(result.elapsedSec()).isEqualTo(1800L);
            assertThat(result.readingElapsedSec()).isEqualTo(1200L);
            assertThat(active.readingSecondsAt(LocalDateTime.of(2026, 8, 1, 10, 35))).isEqualTo(1500L);
        }

        @Test
        @DisplayName("12시간 직전에는 이어 읽고 12시간이 되면 FOCUS-008로 거절한다")
        void rejectsExpired() {
            LocalDateTime startedAt = LocalDateTime.of(2026, 8, 1, 10, 0);
            Focus active = runningFocus(startedAt);
            stubOwnedFocus(active);

            serviceAt(startedAt.plusHours(12).minusSeconds(1))
                    .resumeFocus(user.getId(), new FocusRequestDto.FocusResume(active.getId(), 1));

            UUID current = active.getRunSessionId();
            assertFocusError(() -> serviceAt(startedAt.plusHours(12))
                    .resumeFocus(user.getId(), new FocusRequestDto.FocusResume(active.getId(), 2)),
                    FocusErrorCode.FOCUS_EXPIRED);
            assertThat(active.getRunSessionId()).isEqualTo(current);
            assertThat(active.getStateVersion()).isEqualTo(2);
        }

        @Test
        @DisplayName("버전이 다르거나 이미 끝난 포커스는 FOCUS-007로 거절한다")
        void rejectsChangedState() {
            Focus active = runningFocus(LocalDateTime.of(2026, 8, 1, 10, 0));
            stubOwnedFocus(active);
            FocusService service = serviceAt(LocalDateTime.of(2026, 8, 1, 10, 30));

            assertFocusError(() -> service.resumeFocus(user.getId(),
                    new FocusRequestDto.FocusResume(active.getId(), 2)), FocusErrorCode.FOCUS_STATE_CHANGED);
            active.endFocus(LocalDateTime.of(2026, 8, 1, 10, 20));
            assertFocusError(() -> service.resumeFocus(user.getId(),
                    new FocusRequestDto.FocusResume(active.getId(), 1)), FocusErrorCode.FOCUS_STATE_CHANGED);
            assertThat(active.getStateVersion()).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("일시정지")
    class ChangePause {

        @Test
        @DisplayName("여러 번 정지해도 정지한 시간만 빼고, 12시간이 지나도 현재 기기에는 허용한다")
        void excludesEveryPause() {
            LocalDateTime startedAt = LocalDateTime.of(2026, 8, 1, 10, 0);
            Focus active = runningFocus(startedAt);
            UUID run = active.getRunSessionId();
            stubOwnedFocus(active);

            pauseAt(startedAt.plusMinutes(20), active, run, 1, true);
            pauseAt(startedAt.plusMinutes(30), active, run, 2, false);
            pauseAt(startedAt.plusMinutes(40), active, run, 3, true);
            pauseAt(startedAt.plusMinutes(45), active, run, 4, false);
            FocusResponseDto.FocusRun result = pauseAt(startedAt.plusHours(13), active, run, 5, true);

            assertThat(result.runSessionId()).isEqualTo(run);
            assertThat(result.isPaused()).isTrue();
            assertThat(result.expired()).isTrue();
            assertThat(result.stateVersion()).isEqualTo(6);
            assertThat(result.readingElapsedSec()).isEqualTo(13 * 3600L - 15 * 60L);
            verifyNoInteractions(eventPublisher);
        }

        @Test
        @DisplayName("이미 원하는 상태면 정지 시각과 버전을 바꾸지 않는다")
        void keepsSameState() {
            LocalDateTime startedAt = LocalDateTime.of(2026, 8, 1, 10, 0);
            Focus active = runningFocus(startedAt);
            stubOwnedFocus(active);
            pauseAt(startedAt.plusMinutes(20), active, active.getRunSessionId(), 1, true);

            FocusResponseDto.FocusRun result =
                    pauseAt(startedAt.plusMinutes(30), active, active.getRunSessionId(), 2, true);

            assertThat(result.stateVersion()).isEqualTo(2);
            assertThat(result.readingElapsedSec()).isEqualTo(1200L);
        }

        @Test
        @DisplayName("이전 기기는 FOCUS-006, 오래된 버전과 끝난 포커스는 FOCUS-007로 거절한다")
        void rejectsStaleRequest() {
            LocalDateTime startedAt = LocalDateTime.of(2026, 8, 1, 10, 0);
            Focus active = runningFocus(startedAt);
            UUID previous = active.getRunSessionId();
            active.resume(startedAt.plusMinutes(5));
            stubOwnedFocus(active);
            LocalDateTime now = startedAt.plusMinutes(10);

            // 세션과 버전이 모두 다르면 진행 권한을 먼저 판정한다.
            assertFocusError(() -> pauseAt(now, active, previous, 1, true), FocusErrorCode.FOCUS_RUN_REPLACED);
            assertFocusError(() -> pauseAt(now, active, active.getRunSessionId(), 1, true),
                    FocusErrorCode.FOCUS_STATE_CHANGED);
            assertThat(active.isPaused()).isFalse();
            active.endFocus(now);
            assertFocusError(() -> pauseAt(now, active, active.getRunSessionId(), 2, true),
                    FocusErrorCode.FOCUS_STATE_CHANGED);
        }

        private FocusResponseDto.FocusRun pauseAt(
                LocalDateTime now, Focus focus, UUID run, int version, boolean paused) {
            return serviceAt(now).changePause(
                    user.getId(), focus.getId(), new FocusRequestDto.FocusPause(run, version, paused));
        }
    }

    @Nested
    @DisplayName("진행 권한을 확인하는 포커스 종료")
    class EndFocusWithMode {

        @Test
        @DisplayName("진행 화면 종료는 일시정지 전까지의 서버 독서 시간을 쓰고 durationSec을 무시한다")
        void currentRunUsesServerReadingTime() {
            Focus active = runningFocus(LocalDateTime.of(2026, 8, 1, 10, 0));
            active.changePause(true, LocalDateTime.of(2026, 8, 1, 10, 20));
            stubOwnedAndGeneratedIds(active);

            FocusResponseDto.FocusEnd result = serviceAt(LocalDateTime.of(2026, 8, 1, 10, 30))
                    .endFocus(user.getId(), new FocusRequestDto.FocusEnd(active.getId(), 72, true, 5,
                            FocusRequestDto.EndMode.CURRENT_RUN, active.getRunSessionId(), 2));

            assertThat(result.outcome()).isEqualTo(FocusResponseDto.EndOutcome.COMPLETED);
            assertThat(result.durationSec()).isEqualTo(1200);
            assertThat(result.endedAt()).isEqualTo(LocalDateTime.of(2026, 8, 1, 10, 20));
            assertThat(result.page()).isEqualTo(72);
            assertThat(result.readingStatus()).isEqualTo("FINISHED");
        }

        @Test
        @DisplayName("정지했다가 다음 날 이어 읽은 시간은 시작 시각부터 이어서 전날에 기록한다")
        void recordsContinuouslyFromStart() {
            Focus active = runningFocus(LocalDateTime.of(2026, 8, 1, 22, 0));
            active.changePause(true, LocalDateTime.of(2026, 8, 1, 22, 20));
            active.resume(LocalDateTime.of(2026, 8, 2, 8, 0));
            stubOwnedAndGeneratedIds(active);

            FocusResponseDto.FocusEnd result = serviceAt(LocalDateTime.of(2026, 8, 2, 8, 30))
                    .endFocus(user.getId(), currentRunEnd(active));

            assertThat(savedRows()).containsExactly(active);
            assertThat(result.durationSec()).isEqualTo(3000);
            assertThat(result.endedAt()).isEqualTo(LocalDateTime.of(2026, 8, 1, 22, 50));
        }

        @Test
        @DisplayName("독서 시간 자체가 자정을 넘으면 기존처럼 날짜별로 나눈다")
        void splitsReadingTimeAtMidnight() {
            Focus active = runningFocus(LocalDateTime.of(2026, 8, 1, 23, 0));
            active.changePause(true, LocalDateTime.of(2026, 8, 1, 23, 30));
            active.changePause(false, LocalDateTime.of(2026, 8, 1, 23, 40));
            stubOwnedAndGeneratedIds(active);

            serviceAt(LocalDateTime.of(2026, 8, 2, 0, 40)).endFocus(user.getId(), currentRunEnd(active));

            assertThat(savedRows()).extracting(Focus::getDurationSec).containsExactly(3600, 1800);
        }

        @Test
        @DisplayName("여기서 종료는 page·isFinished를 무시하고 기존 완독일과 페이지를 유지한다")
        void recoveryKeepsLibraryState() {
            library.recordPage(50);
            library.updateStatus(ReadingStatus.FINISHED, LocalDate.of(2026, 7, 1));
            Focus active = runningFocus(LocalDateTime.of(2026, 8, 1, 10, 0));
            stubOwnedAndGeneratedIds(active);

            FocusResponseDto.FocusEnd result = serviceAt(LocalDateTime.of(2026, 8, 1, 10, 30))
                    .endFocus(user.getId(), new FocusRequestDto.FocusEnd(active.getId(), 99, true, null,
                            FocusRequestDto.EndMode.RECOVERY, null, 1));

            assertThat(result.durationSec()).isEqualTo(1800);
            assertThat(result.page()).isEqualTo(50);
            assertThat(active.getEndPage()).isNull();
            assertThat(library.getReadingStatus()).isEqualTo(ReadingStatus.FINISHED);
            assertThat(library.getEndedAt()).isEqualTo(LocalDate.of(2026, 7, 1));
            verifyMonthlyEvent(Set.of(YearMonth.of(2026, 8)), false);
        }

        @Test
        @DisplayName("12시간이 지나면 여기서 종료는 FOCUS-008, 진행 화면 종료는 정상 기록한다")
        void handlesExpiredByMode() {
            LocalDateTime startedAt = LocalDateTime.of(2026, 8, 1, 0, 0);
            Focus active = runningFocus(startedAt);
            stubOwnedFocus(active);

            assertFocusError(() -> serviceAt(startedAt.plusHours(12)).endFocus(user.getId(),
                    new FocusRequestDto.FocusEnd(active.getId(), null, null, null,
                            FocusRequestDto.EndMode.RECOVERY, null, 1)), FocusErrorCode.FOCUS_EXPIRED);
            assertThat(active.isInProgress()).isTrue();

            stubOwnedAndGeneratedIds(active);
            assertThat(serviceAt(startedAt.plusHours(12)).endFocus(user.getId(), currentRunEnd(active)).durationSec())
                    .isEqualTo(12 * 3600);
        }

        @Test
        @DisplayName("이어 읽은 뒤에는 이전 기기와 구 클라이언트의 종료, 오래된 안내창의 종료를 거절한다")
        void rejectsStaleEnd() {
            LocalDateTime startedAt = LocalDateTime.of(2026, 8, 1, 10, 0);
            Focus active = runningFocus(startedAt);
            FocusRequestDto.FocusEnd previousRun = currentRunEnd(active);
            active.resume(startedAt.plusMinutes(5));
            stubOwnedFocus(active);
            FocusService service = serviceAt(startedAt.plusMinutes(10));

            assertFocusError(() -> service.endFocus(user.getId(), previousRun), FocusErrorCode.FOCUS_RUN_REPLACED);
            assertFocusError(() -> service.endFocus(user.getId(), legacyEnd(active.getId(), null, false, 300)),
                    FocusErrorCode.FOCUS_RUN_REPLACED);
            assertFocusError(() -> service.endFocus(user.getId(), new FocusRequestDto.FocusEnd(
                    active.getId(), null, null, null, FocusRequestDto.EndMode.RECOVERY, null, 1)),
                    FocusErrorCode.FOCUS_STATE_CHANGED);
            assertThat(active.isInProgress()).isTrue();
            verify(focusRepository, never()).saveAllAndFlush(any());
        }

        @Test
        @DisplayName("이미 끝난 포커스는 진행 권한이 달라도 기존 결과를 반환한다")
        void returnsTerminalOutcomeWithoutPermission() {
            Focus abandoned = runningFocus(LocalDateTime.of(2026, 8, 1, 10, 0));
            abandoned.abandon(LocalDateTime.of(2026, 8, 1, 23, 0));
            stubOwnedFocus(abandoned);

            assertThat(serviceAt(LocalDateTime.of(2026, 8, 2, 10, 0))
                    .endFocus(user.getId(), new FocusRequestDto.FocusEnd(abandoned.getId(), null, false, null,
                            FocusRequestDto.EndMode.CURRENT_RUN, UUID.randomUUID(), 9)).outcome())
                    .isEqualTo(FocusResponseDto.EndOutcome.ABANDONED);
        }

        private FocusRequestDto.FocusEnd currentRunEnd(Focus focus) {
            return new FocusRequestDto.FocusEnd(focus.getId(), null, false, null,
                    FocusRequestDto.EndMode.CURRENT_RUN, focus.getRunSessionId(), focus.getStateVersion());
        }
    }

    @Nested
    @DisplayName("포커스 삭제")
    class DeleteFocus {
        @Test
        @DisplayName("분할 세션 전체를 삭제하고 누적 시간과 영향 월만 갱신한다")
        void deleteFocus_분할세션전체삭제() {
            Focus first = activeFocus(LocalDateTime.of(2026, 8, 31, 23, 0));
            first.endFocus(LocalDateTime.of(2026, 9, 1, 0, 0));
            Focus second = Focus.builder().library(library).sessionId(first.getSessionId())
                    .startedAt(LocalDateTime.of(2026, 9, 1, 0, 0))
                    .endedAt(LocalDateTime.of(2026, 9, 1, 0, 30)).durationSec(1800).build();
            ReflectionTestUtils.setField(second, "id", 101L);
            library.recordFocus(6000);
            library.recordPage(72);
            library.updateStatus(ReadingStatus.FINISHED);
            stubOwnedFocus(second);
            given(focusRepository.findByLibraryAndSessionIdOrderByIdAsc(library, second.getSessionId()))
                    .willReturn(List.of(first, second));

            serviceAt(LocalDateTime.of(2026, 9, 1, 1, 0)).deleteFocus(user.getId(), second.getId());

            verify(focusRepository).deleteAll(List.of(first, second));
            verify(timelineRepository).deleteByLibraryAndTypeAndTargetIdIn(library, TimelineType.FOCUS, List.of(100L, 101L));
            assertThat(library.getFocusSec()).isEqualTo(600L);
            assertThat(library.getPage()).isEqualTo(72);
            assertThat(library.getReadingStatus()).isEqualTo(ReadingStatus.FINISHED);
            verifyMonthlyEvent(Set.of(YearMonth.of(2026, 8), YearMonth.of(2026, 9)), false);
        }

        @Test
        @DisplayName("진행 중인 포커스는 삭제하지 않는다")
        void deleteFocus_진행중거부() {
            Focus active = activeFocus(LocalDateTime.of(2026, 8, 1, 10, 0));
            stubOwnedFocus(active);

            assertThatThrownBy(() -> serviceAt(active.getStartedAt()).deleteFocus(user.getId(), active.getId()))
                    .isInstanceOf(CustomException.class).extracting("errorCode")
                    .isEqualTo(FocusErrorCode.FOCUS_NOT_ENDED);
            verify(focusRepository, never()).deleteAll(any());
            verifyNoInteractions(timelineRepository, eventPublisher);
        }

        @Test
        @DisplayName("다른 사용자의 서재는 조회되지 않은 것으로 처리한다")
        void deleteFocus_권한없음() {
            given(focusRepository.findLibraryIdById(100L)).willReturn(Optional.of(library.getId()));
            given(libraryRepository.findByIdAndUserIdForUpdate(library.getId(), user.getId()))
                    .willReturn(Optional.empty());

            assertThatThrownBy(() -> serviceAt(LocalDateTime.of(2026, 8, 1, 10, 0)).deleteFocus(user.getId(), 100L))
                    .isInstanceOf(CustomException.class).extracting("errorCode")
                    .isEqualTo(FocusErrorCode.FOCUS_NOT_FOUND);
            verifyNoInteractions(timelineRepository, eventPublisher);
        }
    }

    private FocusService serviceAt(LocalDateTime dateTime) {
        Instant instant = dateTime.atZone(KST).toInstant();
        return new FocusService(
                focusRepository,
                timelineRepository,
                timelineCommandService,
                libraryRepository,
                userRepository,
                eventPublisher,
                Clock.fixed(instant, KST),
                new FocusCompletionSegmenter()
        );
    }

    // 진행 권한을 보내지 않는 구 클라이언트의 종료 요청
    private static FocusRequestDto.FocusEnd legacyEnd(
            Long focusId, Integer page, Boolean isFinished, Integer durationSec) {
        return new FocusRequestDto.FocusEnd(focusId, page, isFinished, durationSec, null, null, null);
    }

    private static void assertFocusError(ThrowingCallable call, FocusErrorCode expected) {
        assertThatThrownBy(call)
                .isInstanceOf(CustomException.class)
                .extracting("errorCode")
                .isEqualTo(expected);
    }

    private Focus runningFocus(LocalDateTime startedAt) {
        Focus focus = activeFocus(startedAt);
        focus.issueRunSession();
        return focus;
    }

    private Focus activeFocus(LocalDateTime startedAt) {
        return activeFocus(library, startedAt);
    }

    private Focus activeFocus(Library focusLibrary, LocalDateTime startedAt) {
        Focus active = Focus.builder()
                .library(focusLibrary)
                .startedAt(startedAt)
                .durationSec(0)
                .build();
        ReflectionTestUtils.setField(active, "id", 100L);
        return active;
    }

    private void stubOwnedFocus(Focus focus) {
        Library focusLibrary = focus.getLibrary();
        Long libraryId = focusLibrary.getId();
        given(focusRepository.findLibraryIdById(focus.getId())).willReturn(Optional.of(libraryId));
        given(libraryRepository.findByIdAndUserIdForUpdate(libraryId, user.getId()))
                .willReturn(Optional.of(focusLibrary));
        given(focusRepository.findByIdAndLibraryUserIdForUpdate(focus.getId(), user.getId()))
                .willReturn(Optional.of(focus));
    }

    private void stubOwnedAndGeneratedIds(Focus active) {
        stubOwnedFocus(active);
        given(focusRepository.saveAllAndFlush(any())).willAnswer(invocation -> {
            List<Focus> rows = invocation.getArgument(0);
            long nextId = 101L;
            for (Focus row : rows) {
                if (row.getId() == null) {
                    ReflectionTestUtils.setField(row, "id", nextId++);
                }
            }
            return rows;
        });
    }

    @SuppressWarnings("unchecked")
    private List<Focus> savedRows() {
        ArgumentCaptor<List<Focus>> captor = ArgumentCaptor.forClass(List.class);
        verify(focusRepository).saveAllAndFlush(captor.capture());
        return captor.getValue();
    }

    private void verifyMonthlyEvent(Set<YearMonth> expectedMonths, boolean onboarding) {
        verify(eventPublisher).publishEvent(argThat((Object event) ->
                event instanceof LibraryCacheInvalidateEvent cacheEvent
                        && cacheEvent.userId().equals(user.getId())
                        && cacheEvent.affectedYearMonths().equals(expectedMonths)
                        && cacheEvent.evictOnboardingGoal() == onboarding
        ));
    }

    private void verifyTimelineEvent(List<Long> expectedFocusIds) {
        verify(eventPublisher).publishEvent(argThat((Object event) ->
                event instanceof FocusTimelineAppendEvent timelineEvent
                        && timelineEvent.focusIds().equals(expectedFocusIds)
        ));
    }
}
