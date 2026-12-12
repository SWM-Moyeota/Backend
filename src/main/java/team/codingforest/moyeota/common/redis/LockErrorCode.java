package team.codingforest.moyeota.common.redis;

import lombok.Getter;
import org.springframework.http.HttpStatus;
import team.codingforest.moyeota.common.exception.ErrorCode;

@Getter
public enum LockErrorCode implements ErrorCode {
	LOCK_BUSY(HttpStatus.CONFLICT, "요청이 몰리고 있습니다. 잠시 후 다시 시도해 주세요."),
	LOCK_KEY_INVALID(HttpStatus.INTERNAL_SERVER_ERROR, "일시적인 오류입니다. 잠시 후 다시 시도해 주세요.");

	private final HttpStatus httpStatus;
	private final String message;

	LockErrorCode(HttpStatus httpStatus, String message) {
		this.httpStatus = httpStatus;
		this.message = message;
	}

	public String getCode() {
		return name();
	}
}
