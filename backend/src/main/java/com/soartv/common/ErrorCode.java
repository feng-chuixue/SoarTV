package com.soartv.common;

import org.springframework.http.HttpStatus;

public enum ErrorCode {

    BAD_REQUEST(40000, "请求参数不合法", HttpStatus.BAD_REQUEST),
    UNAUTHORIZED(40100, "请先登录", HttpStatus.UNAUTHORIZED),
    TOKEN_EXPIRED(40101, "登录已过期，请重新登录", HttpStatus.UNAUTHORIZED),
    INVALID_CREDENTIALS(40102, "用户名或密码错误", HttpStatus.UNAUTHORIZED),
    FORBIDDEN(40300, "没有操作权限", HttpStatus.FORBIDDEN),
    NOT_FOUND(40400, "资源不存在", HttpStatus.NOT_FOUND),
    CONFLICT(40900, "资源冲突", HttpStatus.CONFLICT),
    USERNAME_TAKEN(40901, "用户名已被占用", HttpStatus.CONFLICT),
    CANVAS_VERSION_CONFLICT(40902, "画布已被其他成员修改，请重新载入后再保存", HttpStatus.CONFLICT),
    PAYLOAD_TOO_LARGE(41300, "内容超出限制", HttpStatus.PAYLOAD_TOO_LARGE),
    RATE_LIMITED(42900, "操作过于频繁，请稍后再试", HttpStatus.TOO_MANY_REQUESTS),
    INTERNAL_ERROR(50000, "服务器开小差了，请稍后重试", HttpStatus.INTERNAL_SERVER_ERROR);

    private final int code;
    private final String message;
    private final HttpStatus status;

    ErrorCode(int code, String message, HttpStatus status) {
        this.code = code;
        this.message = message;
        this.status = status;
    }

    public int code() {
        return code;
    }

    public String message() {
        return message;
    }

    public HttpStatus status() {
        return status;
    }
}
