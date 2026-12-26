package com.example.util;

import com.google.gson.JsonObject;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.nio.file.AccessDeniedException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLException;

/** Exceptions from a decoder, filesystem or HTTP client may include the entire source or response. */
public final class MediaDiagnostics {
    private MediaDiagnostics() {}

    /** Use only type information from the cause chain. Never log a Throwable or its message. */
    public static String failure(Throwable error) {
        if (error == null) return "未知错误";
        Throwable cause = error;
        for (int depth = 0; cause != null && depth < 8; depth++, cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException || cause instanceof HttpTimeoutException
                    || cause instanceof TimeoutException) return "连接超时";
            if (cause instanceof UnknownHostException) return "无法解析主机名";
            if (cause instanceof SSLException) return "安全连接失败";
            if (cause instanceof ConnectException) return "连接失败";
            if (cause instanceof AccessDeniedException) return "文件访问被拒绝";
            if (cause instanceof InterruptedException || cause instanceof CancellationException) return "操作已取消";
        }
        return error.getClass().getSimpleName();
    }

    /** Numeric response codes are useful. Titles, account fields, echoed input and response bodies are private. */
    public static String response(JsonObject json) {
        if (json == null) return "无响应";
        var code = json.get("code");
        if (code != null && code.isJsonPrimitive() && code.getAsJsonPrimitive().isNumber()) {
            String text = code.getAsString();
            if (text.matches("[0-9]{3}")) return "code=" + text;
        }
        return "响应格式异常";
    }
}
