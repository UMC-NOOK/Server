package app.nook.focus.service;

import app.nook.book.domain.Book;
import app.nook.book.repository.BookRepository;
import app.nook.focus.domain.Focus;
import app.nook.focus.dto.FocusRequestDto;
import app.nook.focus.dto.FocusResponseDto;
import app.nook.focus.exception.FocusErrorCode;
import app.nook.focus.repository.FocusRepository;
import app.nook.global.common.AbstractPostgresContainerTests;
import app.nook.global.config.ClockConfig;
import app.nook.global.config.QueryDslConfig;
import app.nook.global.exception.CustomException;
import app.nook.library.domain.Library;
import app.nook.library.repository.LibraryRepository;
import app.nook.timeline.service.TimelineCommandService;
import app.nook.user.domain.User;
import app.nook.user.domain.enums.UserRole;
import app.nook.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

@DataJpaTest
@ActiveProfiles("test")
@Import({QueryDslConfig.class, ClockConfig.class, FocusService.class, FocusCompletionSegmenter.class, TimelineCommandService.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class FocusStartConcurrencyTest extends AbstractPostgresContainerTests {

    @Autowired
    private FocusService focusService;

    @MockitoSpyBean
    private FocusRepository focusRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private BookRepository bookRepository;

    @Autowired
    private LibraryRepository libraryRepository;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private Clock clock;

    private ExecutorService executor;
    private User user;
    private Book firstBook;
    private Book secondBook;

    @BeforeEach
    void setUp() {
        focusRepository.deleteAll();
        libraryRepository.deleteAll();
        bookRepository.deleteAll();
        userRepository.deleteAll();
        user = userRepository.saveAndFlush(User.builder()
                .email("focus-concurrency@example.com")
                .nickName("포커스테스터")
                .provider("google")
                .providerId("focus-concurrency")
                .role(UserRole.USER)
                .build());
        firstBook = bookRepository.saveAndFlush(Book.builder().title("첫 번째 책").author("저자").build());
        secondBook = bookRepository.saveAndFlush(Book.builder().title("두 번째 책").author("저자").build());
        libraryRepository.saveAndFlush(Library.builder().user(user).book(firstBook).build());
        libraryRepository.saveAndFlush(Library.builder().user(user).book(secondBook).build());
        executor = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        executor.shutdownNow();
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS), "executor가 종료되어야 한다");
        focusRepository.deleteAll();
        libraryRepository.deleteAll();
        bookRepository.deleteAll();
        userRepository.deleteAll();
    }

    @ParameterizedTest(name = "동시 시작 시 하나만 성공한다: 같은 책={0}")
    @ValueSource(booleans = {true, false})
    void onlyOneStartSucceeds(boolean sameBook) throws Exception {
        forceConcurrentSaveAttempt();

        List<FocusErrorCode> outcomes = runConcurrently(
                firstBook.getId(), sameBook ? firstBook.getId() : secondBook.getId());

        assertThat(outcomes).containsExactlyInAnyOrder(null, FocusErrorCode.FOCUS_ALREADY_IN_PROGRESS);
        assertThat(focusRepository.findAll()).singleElement()
                .satisfies(focus -> assertThat(focus.getEndedAt()).isNull());
    }

    @Test
    void 만료된_포커스가_있을_때_동시_시작하면_하나만_비정상_종료하고_하나만_시작한다() throws Exception {
        Focus expired = saveExpiredFocus();
        forceConcurrentSaveAttempt();

        List<FocusErrorCode> outcomes = runConcurrently(firstBook.getId(), secondBook.getId());

        assertThat(outcomes).containsExactlyInAnyOrder(null, FocusErrorCode.FOCUS_ALREADY_IN_PROGRESS);
        assertThat(focusRepository.findById(expired.getId())).get()
                .satisfies(focus -> assertThat(focus.getAbandonedAt()).isNotNull());
        assertThat(focusRepository.findInProgressIdsByUserId(user.getId())).hasSize(1);
    }

    @Test
    void 만료된_포커스를_시작과_종료가_동시에_처리하면_한쪽_결과만_남는다() throws Exception {
        Focus expired = saveExpiredFocus();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<FocusErrorCode> starter = executor.submit(() ->
                    startAfterSignal(user, secondBook.getId(), ready, start));
            Future<FocusResponseDto.FocusEnd> ender = executor.submit(() -> {
                ready.countDown();
                assertTrue(start.await(5, TimeUnit.SECONDS), "동시 종료 신호를 받아야 한다");
                return focusService.endFocus(user.getId(),
                        new FocusRequestDto.FocusEnd(expired.getId(), null, false, null, null, null, null));
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS), "두 작업자가 준비되어야 한다");
            start.countDown();

            assertThat(starter.get(10, TimeUnit.SECONDS)).isNull();
            FocusResponseDto.EndOutcome outcome = ender.get(10, TimeUnit.SECONDS).outcome();
            Focus reloaded = focusRepository.findById(expired.getId()).orElseThrow();
            if (outcome == FocusResponseDto.EndOutcome.COMPLETED) {
                assertThat(reloaded.getEndedAt()).isNotNull();
                assertThat(reloaded.getAbandonedAt()).isNull();
            } else {
                assertThat(outcome).isEqualTo(FocusResponseDto.EndOutcome.ABANDONED);
                assertThat(reloaded.getEndedAt()).isNull();
                assertThat(reloaded.getAbandonedAt()).isNotNull();
            }
            assertThat(focusRepository.findInProgressIdsByUserId(user.getId())).hasSize(1);
        } finally {
            start.countDown();
        }
    }

    @Test
    void 새_포커스의_서재가_없어_실패하면_비정상_종료도_롤백한다() {
        Focus expired = saveExpiredFocus();
        Book notInLibrary = bookRepository.saveAndFlush(Book.builder().title("서재에 없는 책").author("저자").build());

        assertThatThrownBy(() -> focusService.startFocus(user, new FocusRequestDto.FocusStart(notInLibrary.getId())))
                .isInstanceOf(CustomException.class)
                .extracting("errorCode")
                .isEqualTo(FocusErrorCode.LIBRARY_NOT_FOUND);
        assertThat(focusRepository.findById(expired.getId())).get()
                .satisfies(focus -> assertThat(focus.getAbandonedAt()).isNull());
    }

    @Test
    void 두_기기에서_동시에_이어_읽으면_하나만_성공한다() throws Exception {
        FocusResponseDto.FocusRun run = startFirstBook();
        Callable<Object> resume = () -> focusService.resumeFocus(user.getId(), resumeOf(run));

        List<Object> results = runTogether(resume, resume);

        assertThat(results).containsOnlyOnce(FocusErrorCode.FOCUS_STATE_CHANGED);
        FocusResponseDto.FocusRun winner = results.stream()
                .filter(FocusResponseDto.FocusRun.class::isInstance)
                .map(FocusResponseDto.FocusRun.class::cast)
                .findFirst().orElseThrow();
        assertThat(focusRepository.findById(run.focusId())).get().satisfies(focus -> {
            assertThat(focus.getRunSessionId()).isEqualTo(winner.runSessionId());
            assertThat(focus.getStateVersion()).isEqualTo(2);
        });
    }

    @Test
    void 이어_읽기와_원래_탭의_종료가_동시에_오면_먼저_처리된_쪽만_반영한다() throws Exception {
        FocusResponseDto.FocusRun run = startFirstBook();

        List<Object> results = runTogether(
                () -> focusService.resumeFocus(user.getId(), resumeOf(run)),
                () -> focusService.endFocus(user.getId(), endOf(run)));

        Focus focus = focusRepository.findById(run.focusId()).orElseThrow();
        if (results.get(0) instanceof FocusResponseDto.FocusRun) {
            assertThat(results.get(1)).isEqualTo(FocusErrorCode.FOCUS_RUN_REPLACED);
            assertThat(focus.isInProgress()).isTrue();
        } else {
            assertThat(results.get(0)).isEqualTo(FocusErrorCode.FOCUS_STATE_CHANGED);
            assertThat(results.get(1)).isInstanceOf(FocusResponseDto.FocusEnd.class);
            assertThat(focus.getEndedAt()).isNotNull();
        }
    }

    @Test
    void 일시정지와_종료가_동시에_오면_먼저_처리된_쪽만_반영한다() throws Exception {
        FocusResponseDto.FocusRun run = startFirstBook();

        List<Object> results = runTogether(
                () -> focusService.changePause(user.getId(), run.focusId(),
                        new FocusRequestDto.FocusPause(run.runSessionId(), run.stateVersion(), true)),
                () -> focusService.endFocus(user.getId(), endOf(run)));

        assertThat(results).containsOnlyOnce(FocusErrorCode.FOCUS_STATE_CHANGED);
        Focus focus = focusRepository.findById(run.focusId()).orElseThrow();
        assertThat(focus.isInProgress()).isEqualTo(results.get(0) instanceof FocusResponseDto.FocusRun);
    }

    private FocusResponseDto.FocusRun startFirstBook() {
        return focusService.startFocus(user, new FocusRequestDto.FocusStart(firstBook.getId()));
    }

    private FocusRequestDto.FocusResume resumeOf(FocusResponseDto.FocusRun run) {
        return new FocusRequestDto.FocusResume(run.focusId(), run.stateVersion());
    }

    private FocusRequestDto.FocusEnd endOf(FocusResponseDto.FocusRun run) {
        return new FocusRequestDto.FocusEnd(run.focusId(), null, false, null,
                FocusRequestDto.EndMode.CURRENT_RUN, run.runSessionId(), run.stateVersion());
    }

    // 두 작업을 같은 순간에 시작해 응답 또는 FocusErrorCode를 순서대로 돌려준다.
    private List<Object> runTogether(Callable<Object> first, Callable<Object> second) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        List<Future<Object>> futures = Stream.of(first, second)
                .map(task -> executor.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    try {
                        return task.call();
                    } catch (CustomException exception) {
                        return (Object) exception.getErrorCode();
                    }
                }))
                .toList();
        return List.of(futures.get(0).get(10, TimeUnit.SECONDS), futures.get(1).get(10, TimeUnit.SECONDS));
    }

    private Focus saveExpiredFocus() {
        Library library = libraryRepository.findByUserIdAndBookId(user.getId(), firstBook.getId()).orElseThrow();
        return focusRepository.saveAndFlush(Focus.builder()
                .library(library)
                .startedAt(LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS).minusHours(13))
                .durationSec(0)
                .build());
    }

    private void forceConcurrentSaveAttempt() {
        CountDownLatch savesReady = new CountDownLatch(2);
        doAnswer(invocation -> {
            savesReady.countDown();
            savesReady.await(1, TimeUnit.SECONDS);
            Focus focus = invocation.getArgument(0);
            entityManager.persist(focus);
            return focus;
        }).when(focusRepository).save(any(Focus.class));
    }

    private List<FocusErrorCode> runConcurrently(Long firstBookId, Long secondBookId) throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<FocusErrorCode> first = executor.submit(() ->
                    startAfterSignal(user, firstBookId, ready, start));
            Future<FocusErrorCode> second = executor.submit(() ->
                    startAfterSignal(user, secondBookId, ready, start));
            assertTrue(ready.await(5, TimeUnit.SECONDS), "두 작업자가 준비되어야 한다");
            start.countDown();

            return Arrays.asList(
                    first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        } finally {
            start.countDown();
        }
    }

    private FocusErrorCode startAfterSignal(User user, Long bookId, CountDownLatch ready, CountDownLatch start)
            throws InterruptedException {
        ready.countDown();
        assertTrue(start.await(5, TimeUnit.SECONDS), "동시 시작 신호를 받아야 한다");
        try {
            focusService.startFocus(user, new FocusRequestDto.FocusStart(bookId));
            return null;
        } catch (CustomException exception) {
            assertThat(exception.getErrorCode()).isEqualTo(FocusErrorCode.FOCUS_ALREADY_IN_PROGRESS);
            return FocusErrorCode.FOCUS_ALREADY_IN_PROGRESS;
        }
    }
}
