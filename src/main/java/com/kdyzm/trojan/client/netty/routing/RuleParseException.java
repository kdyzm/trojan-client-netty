package com.kdyzm.trojan.client.netty.routing;

public class RuleParseException extends RuntimeException {

    private final int lineNumber;

    public RuleParseException(int lineNumber, String message) {
        super("第 " + lineNumber + " 行: " + message);
        this.lineNumber = lineNumber;
    }

    public int getLineNumber() {
        return lineNumber;
    }
}
