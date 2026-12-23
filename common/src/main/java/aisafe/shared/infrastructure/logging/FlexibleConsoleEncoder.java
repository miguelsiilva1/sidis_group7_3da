package aisafe.shared.infrastructure.logging;

import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.encoder.EncoderBase;
import org.springframework.boot.logging.logback.StructuredLogEncoder;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Console Logback encoder that delegates to Spring Boot's {@link StructuredLogEncoder} when
 * {@code logging.structured.format.console} is set (e.g. {@code logstash}, {@code ecs}, {@code gelf})
 * and falls back to {@link PatternLayoutEncoder} when empty or {@code plain}.
 *
 * <p>Needed because {@code logback-spring.xml} configures the separate {@code AUDIT} file appender
 * alongside {@code CONSOLE}; including Boot's {@code console-appender.xml} directly would ignore
 * {@code logging.structured.format.console}.</p>
 */
public class FlexibleConsoleEncoder extends EncoderBase<ILoggingEvent> {

    private String format;
    private String pattern = "%d{yyyy-MM-dd'T'HH:mm:ss.SSSXXX} %5p [%X{nodeId:-},%X{correlationId:-},%X{sagaId:-}] %m%n";
    private Charset charset = StandardCharsets.UTF_8;
    private EncoderBase<ILoggingEvent> delegate;

    public void setFormat(String format) {
        this.format = format;
    }

    public void setPattern(String pattern) {
        this.pattern = pattern;
    }

    public void setCharset(Charset charset) {
        this.charset = charset;
    }

    @Override
    public void start() {
        String normalized = format == null ? "" : format.trim();
        if (!normalized.isEmpty() && !"plain".equalsIgnoreCase(normalized)
                && !normalized.endsWith("_IS_UNDEFINED")) {
            StructuredLogEncoder structured = new StructuredLogEncoder();
            structured.setContext(getContext());
            structured.setFormat(normalized);
            structured.setCharset(charset);
            structured.start();
            this.delegate = structured;
        } else {
            PatternLayoutEncoder plain = new PatternLayoutEncoder();
            plain.setContext(getContext());
            plain.setPattern(pattern);
            plain.setCharset(charset);
            plain.start();
            this.delegate = plain;
        }
        super.start();
    }

    @Override
    public void stop() {
        if (delegate != null) {
            delegate.stop();
        }
        super.stop();
    }

    @Override
    public byte[] headerBytes() {
        return delegate != null ? delegate.headerBytes() : new byte[0];
    }

    @Override
    public byte[] encode(ILoggingEvent event) {
        return delegate.encode(event);
    }

    @Override
    public byte[] footerBytes() {
        return delegate != null ? delegate.footerBytes() : new byte[0];
    }
}
