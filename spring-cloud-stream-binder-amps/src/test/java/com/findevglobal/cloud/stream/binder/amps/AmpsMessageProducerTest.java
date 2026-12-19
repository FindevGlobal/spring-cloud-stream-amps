package com.findevglobal.cloud.stream.binder.amps;

import com.crankuptheamps.client.Command;
import com.crankuptheamps.client.Message;
import com.crankuptheamps.client.MessageHandler;
import com.crankuptheamps.client.fields.Field;
import com.findevglobal.cloud.stream.binder.amps.connection.AmpsConnection;
import com.findevglobal.cloud.stream.binder.amps.connection.AmpsConnectionFactory;
import com.findevglobal.cloud.stream.binder.amps.integration.Dto;
import com.findevglobal.cloud.stream.binder.amps.properties.AmpsConsumerProperties;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.cloud.stream.binder.ExtendedConsumerProperties;
import org.springframework.messaging.MessageHandlingException;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.support.MessageBuilder;
import tools.jackson.core.JsonParser;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.exc.InvalidDefinitionException;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.exc.UnrecognizedPropertyException;
import tools.jackson.databind.exc.ValueInstantiationException;
import tools.jackson.databind.json.JsonMapper;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class AmpsMessageProducerTest {

    private final JsonMapper mapper = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();

    @Test
    public void skipsMalformedJson() {
        StreamReadException cause = Assertions.assertThrows(StreamReadException.class,
                () -> mapper.readValue("{\"id\":}", Dto.class));
        assertSkipped(cause);
    }

    @Test
    public void skipsUnknownProperty() {
        UnrecognizedPropertyException cause = Assertions.assertThrows(UnrecognizedPropertyException.class,
                () -> mapper.readValue("{\"id\":\"1\",\"user\":{\"id\":\"test\"}}", Dto.class));
        assertSkipped(cause);
    }

    @Test
    public void skipsTypeMismatch() {
        MismatchedInputException cause = Assertions.assertThrows(MismatchedInputException.class,
                () -> mapper.readValue("{\"id\":\"1\",\"message\":{\"nested\":1}}", Dto.class));
        assertSkipped(cause);
    }

    @Test
    public void skipsNullForPrimitive() {
        MismatchedInputException cause = Assertions.assertThrows(MismatchedInputException.class,
                () -> mapper.readValue("{\"value\":null}", Primitive.class));
        assertSkipped(cause);
    }

    @Test
    public void skipsReadConstraintViolation() {
        StreamConstraintsException cause = Assertions.assertThrows(StreamConstraintsException.class,
                () -> mapper.readTree("[" + "1".repeat(1001) + "]"));
        assertSkipped(cause);
    }

    @Test
    public void skipsJacksonCauseOfSpringCloudFunctionWrapper() {
        StreamReadException jackson = Assertions.assertThrows(StreamReadException.class,
                () -> mapper.readValue("{\"id\":}", Dto.class));
        assertSkipped(new IllegalStateException("Failed to convert JSON to class Dto: boom", jackson));
    }

    @Test
    public void skipsMessageConversionException() {
        assertSkipped(new MessageConversionException("boom"));
    }

    @Test
    public void skipsRawBytesClassCastException() {
        ClassCastException cause = new ClassCastException(
                "class [B cannot be cast to class com.findevglobal.cloud.stream.binder.amps.integration.Dto");
        Assertions.assertTrue(AmpsMessageProducer.isContentConversionFailure(new MessagingException("boom", cause)));
    }

    @Test
    public void retriesInvalidDefinition() {
        InvalidDefinitionException cause = Assertions.assertThrows(InvalidDefinitionException.class,
                () -> mapper.readValue("{}", Runnable.class));
        assertRetried(cause);
        assertRetried(new IllegalStateException("Failed to convert JSON to interface java.lang.Runnable", cause));
    }

    @Test
    public void retriesSpringCloudFunctionCollectionLimit() {
        DatabindException cause;
        try (JsonParser parser = mapper.createParser("[]")) {
            cause = DatabindException.from(parser, "Collection size exceeds the limit of 1000 elements "
                    + "(configurable with 'spring.cloud.function.json.max-collection-size')");
        }
        assertRetried(cause);
        assertRetried(new IllegalStateException("Collection size exceeds limit of 1000"));
    }

    @Test
    public void retriesValueInstantiationFailure() {
        ValueInstantiationException cause = Assertions.assertThrows(ValueInstantiationException.class,
                () -> mapper.readValue("{}", FailingConstructor.class));
        assertRetried(cause);
    }

    @Test
    public void retriesBusinessExceptions() {
        assertRetried(new IllegalStateException("Business failure"));
        assertRetried(new NullPointerException());
    }

    @Test
    public void acksSkippedMessage() throws Exception {
        Message message = ampsMessage();
        subscribe(true, handlingException(new MessageConversionException("boom"))).invoke(message);
        verify(message).ack();
    }

    @Test
    public void doesNotAckRetriedMessage() throws Exception {
        Message message = ampsMessage();
        subscribe(true, handlingException(new IllegalStateException("Business failure"))).invoke(message);
        verify(message, never()).ack();
    }

    @Test
    public void doesNotAckConversionFailureWhenSkipDisabled() throws Exception {
        Message message = ampsMessage();
        subscribe(false, handlingException(new MessageConversionException("boom"))).invoke(message);
        verify(message, never()).ack();
    }

    @Test
    public void skipsConversionErrorsByDefault() {
        Assertions.assertTrue(new AmpsConsumerProperties().isSkipConversionErrors());
    }

    private static void assertSkipped(Throwable cause) {
        Assertions.assertTrue(AmpsMessageProducer.isContentConversionFailure(handlingException(cause)));
    }

    private static void assertRetried(Throwable cause) {
        Assertions.assertFalse(AmpsMessageProducer.isContentConversionFailure(handlingException(cause)));
    }

    private static MessageHandlingException handlingException(Throwable cause) {
        return new MessageHandlingException(MessageBuilder.withPayload(new byte[0]).build(),
                "error occurred in message handler", cause);
    }

    private static Message ampsMessage() {
        Message message = mock(Message.class);
        when(message.getDataRaw()).thenReturn(new Field("{}"));
        when(message.getData()).thenReturn("{}");
        return message;
    }

    private static MessageHandler subscribe(boolean skipConversionErrors, RuntimeException failure)
            throws Exception {
        AmpsConnection connection = mock(AmpsConnection.class);
        AmpsConnectionFactory connectionFactory = mock(AmpsConnectionFactory.class);
        when(connectionFactory.getConnection()).thenReturn(connection);
        AmpsConsumerProperties extension = new AmpsConsumerProperties();
        extension.setSkipConversionErrors(skipConversionErrors);
        AmpsMessageProducer producer = new AmpsMessageProducer(
                connectionFactory, () -> "/topic", new ExtendedConsumerProperties<>(extension));
        producer.setOutputChannel((msg, timeout) -> {
            throw failure;
        });
        producer.doStart();
        ArgumentCaptor<MessageHandler> handler = ArgumentCaptor.forClass(MessageHandler.class);
        verify(connection).subscribe(any(Command.class), handler.capture());
        return handler.getValue();
    }

    public record Primitive(int value) {
    }

    public static class FailingConstructor {
        public FailingConstructor() {
            throw new IllegalArgumentException("boom");
        }
    }
}
