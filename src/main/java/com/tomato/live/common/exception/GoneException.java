package com.tomato.live.common.exception;

import org.springframework.http.HttpStatus;

public class GoneException extends ApiException {
    public GoneException(String code, String message) {
        super(HttpStatus.GONE, code, message);
    }
}
