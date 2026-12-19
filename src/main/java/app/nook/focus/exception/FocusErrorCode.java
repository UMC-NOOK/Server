package app.nook.focus.exception;

import app.nook.global.response.BaseCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
@AllArgsConstructor
public enum FocusErrorCode implements BaseCode {

    FOCUS_ALREADY_IN_PROGRESS(HttpStatus.CONFLICT, "FOCUS-001", "이미 진행 중인 포커스가 있습니다."),
    FOCUS_NOT_FOUND(HttpStatus.NOT_FOUND, "FOCUS-002", "포커스를 찾을 수 없습니다."),
    FOCUS_NOT_ENDED(HttpStatus.CONFLICT, "FOCUS-005", "진행 중인 포커스는 삭제할 수 없습니다."),
    LIBRARY_NOT_FOUND(HttpStatus.NOT_FOUND, "FOCUS-004", "서재의 책을 찾을 수 없습니다."),
    FOCUS_RUN_REPLACED(HttpStatus.CONFLICT, "FOCUS-006", "다른 탭이나 기기에서 이어 읽고 있는 포커스입니다."),
    FOCUS_STATE_CHANGED(HttpStatus.CONFLICT, "FOCUS-007", "포커스 상태가 변경되었습니다. 다시 조회해 주세요."),
    FOCUS_EXPIRED(HttpStatus.CONFLICT, "FOCUS-008", "12시간이 지난 포커스입니다. 새 포커스를 시작해 주세요.");

    private final HttpStatus httpStatus;
    private final String code;
    private final String message;
}
