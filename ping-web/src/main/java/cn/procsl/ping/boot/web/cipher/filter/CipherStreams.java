package cn.procsl.ping.boot.web.cipher.filter;

import cn.procsl.ping.boot.common.utils.Base62;
import cn.procsl.ping.boot.web.cipher.CipherException;
import cn.procsl.ping.boot.web.cipher.CipherLockupService;

import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.util.Base64;

final class CipherStreams {

    private static final Base62 BASE62 = Base62.createInstance();

    private CipherStreams() {
    }

    static InputStream decodeInput(InputStream input, CipherEncodeType encodeType,
                                   CipherLockupService lockupService) throws IOException {
        try {
            return switch (encodeType) {
                case org -> input;
                case b64 -> Base64.getDecoder().wrap(input);
                case b62 -> new ByteArrayInputStream(BASE62.decode(input.readAllBytes()));
                case ebin -> new CipherInputStream(input,
                    lockupService.lockupDecryptCipher(CipherLockupService.CipherScope.request));
                case eb64 -> new CipherInputStream(Base64.getDecoder().wrap(input),
                    lockupService.lockupDecryptCipher(CipherLockupService.CipherScope.request));
                case eb62 -> {
                    byte[] decoded = BASE62.decode(input.readAllBytes());
                    yield new CipherInputStream(new ByteArrayInputStream(decoded),
                        lockupService.lockupDecryptCipher(CipherLockupService.CipherScope.request));
                }
            };
        } catch (CipherException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new CipherException("请求格式解码失败", ex);
        }
    }

    static OutputStream encodeOutput(OutputStream output, CipherEncodeType encodeType,
                                     CipherLockupService lockupService) {
        try {
            return switch (encodeType) {
                case org -> output;
                case b64 -> new Base64EncryptOutputStream(output);
                case b62 -> new Base62EncryptOutputStream(output);
                case ebin -> new CipherEncryptOutputStream(output,
                    lockupService.lockupEncryptCipher(CipherLockupService.CipherScope.request));
                case eb64 -> new CipherEncryptOutputStream(new Base64EncryptOutputStream(output),
                    lockupService.lockupEncryptCipher(CipherLockupService.CipherScope.request));
                case eb62 -> new CipherEncryptOutputStream(new Base62EncryptOutputStream(output),
                    lockupService.lockupEncryptCipher(CipherLockupService.CipherScope.request));
            };
        } catch (CipherException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new CipherException("响应格式编码失败", ex);
        }
    }

    static void finish(OutputStream output) throws IOException {
        if (output instanceof FinishableOutputStream finishable) {
            finishable.finish();
        } else {
            output.flush();
        }
    }

    private abstract static class FinishableOutputStream extends OutputStream {

        protected final OutputStream out;
        protected boolean finished;

        protected FinishableOutputStream(OutputStream out) {
            this.out = out;
        }

        protected void finishDownstream() throws IOException {
            if (out instanceof FinishableOutputStream target) {
                target.finish();
            } else {
                out.flush();
            }
        }

        protected void closeDownstream() throws IOException {
            if (out instanceof FinishableOutputStream target) {
                target.close();
            } else {
                out.close();
            }
        }

        abstract void finish() throws IOException;

        @Override
        public void close() throws IOException {
            finish();
            closeDownstream();
        }
    }

    private static final class Base64EncryptOutputStream extends FinishableOutputStream {

        private final OutputStream encoded;

        private Base64EncryptOutputStream(OutputStream out) {
            super(out);
            this.encoded = Base64.getEncoder().wrap(new NonClosingOutputStream(out));
        }

        @Override
        public void write(int b) throws IOException {
            encoded.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            encoded.write(b, off, len);
        }

        @Override
        public void flush() throws IOException {
            encoded.flush();
            out.flush();
        }

        @Override
        void finish() throws IOException {
            if (finished) {
                return;
            }
            finished = true;
            encoded.close();
            out.flush();
        }
    }

    private static final class Base62EncryptOutputStream extends FinishableOutputStream {

        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        private Base62EncryptOutputStream(OutputStream out) {
            super(out);
        }

        @Override
        public void write(int b) {
            buffer.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) {
            buffer.write(b, off, len);
        }

        @Override
        public void flush() {
        }

        @Override
        void finish() throws IOException {
            if (finished) {
                return;
            }
            finished = true;
            out.write(BASE62.encode(buffer.toByteArray()));
            out.flush();
        }
    }

    private static final class CipherEncryptOutputStream extends FinishableOutputStream {

        private final Cipher cipher;

        private CipherEncryptOutputStream(OutputStream out, Cipher cipher) {
            super(out);
            this.cipher = cipher;
        }

        @Override
        public void write(int b) throws IOException {
            write(new byte[]{(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (finished) {
                throw new IOException("加密流已结束");
            }
            if (len == 0) {
                return;
            }
            byte[] encrypted = cipher.update(b, off, len);
            if (encrypted != null && encrypted.length > 0) {
                out.write(encrypted);
            }
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        @Override
        void finish() throws IOException {
            if (finished) {
                return;
            }
            finished = true;
            try {
                byte[] last = cipher.doFinal();
                if (last != null && last.length > 0) {
                    out.write(last);
                }
            } catch (GeneralSecurityException ex) {
                throw new IOException("响应加密失败", ex);
            }
            finishDownstream();
        }
    }

    private static final class NonClosingOutputStream extends FilterOutputStream {

        private NonClosingOutputStream(OutputStream out) {
            super(out);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
        }

        @Override
        public void close() throws IOException {
            out.flush();
        }
    }
}
