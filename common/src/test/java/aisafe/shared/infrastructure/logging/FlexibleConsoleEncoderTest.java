package aisafe.shared.infrastructure.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlexibleConsoleEncoderTest {

    @Test
    void emitsJsonWithTraceIdAndSagaIdWhenLogstashFormatConfigured() {
        LoggerContext ctx = new LoggerContext();
        ctx.putObject(Environment.class.getName(), new MockEnvironment());
        Logger logger = ctx.getLogger("aisafe.test");
        FlexibleConsoleEncoder encoder = new FlexibleConsoleEncoder();
        encoder.setContext(ctx);
        encoder.setFormat("logstash");
        encoder.setCharset(StandardCharsets.UTF_8);
        encoder.start();

        LoggingEvent event = new LoggingEvent("fqcn", logger, Level.INFO, "SFO Saga started", null, null);
        event.setMDCPropertyMap(Map.of("traceId", "4bf92f3577b34da6a3ce929d0e0e4736", "sagaId", "saga-42"));

        String line = new String(encoder.encode(event), StandardCharsets.UTF_8);
        encoder.stop();

        JsonNode json = new ObjectMapper().readTree(line);
        assertEquals("SFO Saga started", json.get("message").asString());
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", json.get("traceId").asString());
        assertEquals("saga-42", json.get("sagaId").asString());
    }

    @Test
    void fallsBackToPlainPatternWhenFormatIsEmpty() {
        LoggerContext ctx = new LoggerContext();
        Logger logger = ctx.getLogger("aisafe.test");
        FlexibleConsoleEncoder encoder = new FlexibleConsoleEncoder();
        encoder.setContext(ctx);
        encoder.setFormat("");
        encoder.setCharset(StandardCharsets.UTF_8);
        encoder.start();

        LoggingEvent event = new LoggingEvent("fqcn", logger, Level.INFO, "hello plain", null, null);
        event.setMDCPropertyMap(Map.of("sagaId", "saga-7"));

        String line = new String(encoder.encode(event), StandardCharsets.UTF_8);
        encoder.stop();

        assertTrue(line.contains("hello plain"));
        assertTrue(line.contains("saga-7"));
    }
}
