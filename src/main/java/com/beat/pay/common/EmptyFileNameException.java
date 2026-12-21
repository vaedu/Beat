package com.beat.pay.common;

public class EmptyFileNameException extends BizException {
	public EmptyFileNameException(ErrorCode errorCode) {
		super(errorCode);
	}

	public EmptyFileNameException(ErrorCode errorCode, String message) {
		super(errorCode, message);
	}

	public EmptyFileNameException(ErrorCode errorCode, String message, Object data) {
		super(errorCode, message, data);
	}
}
