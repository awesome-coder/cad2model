package com.example.cad2model.dxf;

public class DxfParseException extends RuntimeException {

    public DxfParseException(String message) {
        super(message);
    }

    public DxfParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
