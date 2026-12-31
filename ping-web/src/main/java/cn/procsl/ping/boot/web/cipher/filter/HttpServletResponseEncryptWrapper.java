package cn.procsl.ping.boot.web.cipher.filter;

import cn.procsl.ping.boot.web.cipher.CipherLockupService;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.MimeType;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;

import static cn.procsl.ping.boot.web.cipher.filter.CipherEncodeType.ENCRYPT_MIME_TYPE_VALUE;

@Slf4j
final class HttpServletResponseEncryptWrapper extends HttpServletResponseWrapper {

    private final CipherLockupService cipherLockupService;
    private final CipherEncodeType encoder;
    private ServletOutputStream outputStream;
    private OutputStream bodyStream;
    private PrintWriter printWriter;
    private Boolean cipherResponse;

    HttpServletResponseEncryptWrapper(HttpServletRequest request,
                                      HttpServletResponse response,
                                      CipherLockupService cipherLockupService,
                                      MimeType mime) {
        super(response);
        this.cipherLockupService = cipherLockupService;
        this.encoder = CipherEncodeType.parse(mime);
    }

    @Override
    public void setContentType(String type) {
        if (type == null || type.isBlank()) {
            super.setContentType(type);
            return;
        }
        if (type.startsWith(ENCRYPT_MIME_TYPE_VALUE)) {
            cipherResponse = CipherEncodeType.isJsonOrXml(
                CipherEncodeType.parseOriginContentType(MimeType.valueOf(type)));
            super.setContentType(type);
            return;
        }
        if (!CipherEncodeType.isJsonOrXml(type)) {
            cipherResponse = false;
            super.setContentType(type);
            return;
        }
        cipherResponse = true;
        super.setContentType(CipherEncodeType.createEncryptionContentType(type, encoder).toString());
    }

    @Override
    public void setContentLength(int len) {
        if (!cipherResponse()) {
            super.setContentLength(len);
        }
    }

    @Override
    public void setContentLengthLong(long len) {
        if (!cipherResponse()) {
            super.setContentLengthLong(len);
        }
    }

    @Override
    public ServletOutputStream getOutputStream() throws IOException {
        if (this.outputStream != null) {
            return this.outputStream;
        }
        if (cipherResponse == null) {
            setContentType(CipherEncodeType.DEFAULT_CONTENT_TYPE);
        }
        final ServletOutputStream out = super.getOutputStream();
        OutputStream newOut = builderOutputStream(out);
        this.bodyStream = newOut;
        this.outputStream = HttpServletOutputStreamAdapter.builder()
                .isReady(out::isReady)
                .setWriteListener(out::setWriteListener)
                .outputStream(newOut)
                .build();
        return this.outputStream;
    }

    OutputStream builderOutputStream(ServletOutputStream out) {
        if (!cipherResponse()) {
            return out;
        }
        return CipherStreams.encodeOutput(out, encoder, cipherLockupService);
    }

    @Override
    public PrintWriter getWriter() throws IOException {
        if (this.printWriter != null) {
            return this.printWriter;
        }
        this.printWriter = new PrintWriter(this.getOutputStream(), true, StandardCharsets.UTF_8);
        return this.printWriter;
    }

    private boolean cipherResponse() {
        if (cipherResponse != null) {
            return cipherResponse;
        }
        String contentType = getContentType();
        if (contentType == null || contentType.isBlank()) {
            return true;
        }
        return CipherEncodeType.isJsonOrXml(contentType);
    }

    void onResponseFinished() {
        try {
            if (this.printWriter != null) {
                this.printWriter.flush();
            }
            if (this.bodyStream != null) {
                CipherStreams.finish(this.bodyStream);
            }
            if (this.outputStream != null) {
                this.outputStream.flush();
            }
        } catch (IOException | RuntimeException ex) {
            log.warn("[CIPHER] 响应流收尾失败: {}", ex.getMessage());
        }
    }
}
