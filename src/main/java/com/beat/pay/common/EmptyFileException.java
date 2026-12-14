package com.beat.pay.common;

public class EmptyFileException extends BizException {

	public EmptyFileException(ErrorCode errorCode) {
		super(errorCode);
	}

	public EmptyFileException(ErrorCode errorCode, String message) {
		super(errorCode, message);
	}

	public EmptyFileException(ErrorCode errorCode, String message, Object data) {
		super(errorCode, message, data);
	}
}
