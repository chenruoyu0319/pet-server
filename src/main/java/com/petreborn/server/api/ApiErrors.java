package com.petreborn.server.api;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ApiErrors {
    @ExceptionHandler(ApiFailure.class)
    ResponseEntity<ErrorBody> handle(ApiFailure failure) {
        return ResponseEntity.status(failure.status())
            .body(new ErrorBody(failure.code(), failure.getMessage(), UUID.randomUUID().toString()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<ErrorBody> handleInvalidInput() {
        return handle(new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "请求数据格式不正确"));
    }

    record ErrorBody(String code, String message, String traceId) {
    }
}
