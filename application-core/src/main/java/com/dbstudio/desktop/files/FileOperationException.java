package com.dbstudio.desktop.files;

public final class FileOperationException extends RuntimeException {
    private final String code;
    public FileOperationException(String code, String message) { super(message); this.code = code; }
    public String code() { return code; }
}
