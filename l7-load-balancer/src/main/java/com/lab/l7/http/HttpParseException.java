package com.lab.l7.http;

import java.io.IOException;

public class HttpParseException extends IOException {

    private static final long serialVersionUID = 1L;

    private final int status;

    public HttpParseException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
