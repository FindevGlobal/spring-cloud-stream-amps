package com.findevglobal.cloud.stream.binder.amps.integration;

import com.findevglobal.cloud.stream.binder.amps.integration.function.TestFunctionApp;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.UUID;

import static org.awaitility.Awaitility.await;

@SpringBootTest(classes = TestFunctionApp.class)
@ActiveProfiles("test-function")
public class MessageProcessingFunctionTest extends BaseDockerIntegrationTest {

    @Autowired
    private StreamBridge streamBridge;

    @Test
    public void checkCloudFunctions() {
        Dto dto = Dto.dto("test");
        streamBridge.send(
                "output1",
                MessageBuilder.withPayload(dto).build()
        );
        await()
                .atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> Assertions.assertTrue(
                        Inputs.INPUT.contains(dto)
                ));
    }

    @Test
    public void ackBadMessages() {
        // Root /id is required by the /topic2 SOW key; the unknown "user" property fails with FAIL_ON_UNKNOWN_PROPERTIES
        String json = "{\"id\":\"" + UUID.randomUUID() + "\",\"user\":{\"id\":\"test\"}}";
        assertBadMessageSkipped(json);
    }

    @Test
    public void ackTypeMismatchMessages() {
        // Root /id is required by the /topic2 SOW key; "message" must be a String, not an object
        String json = "{\"id\":\"" + UUID.randomUUID() + "\",\"message\":{\"nested\":1}}";
        assertBadMessageSkipped(json);
    }

    private void assertBadMessageSkipped(String badJson) {
        Dto dto = Dto.dto("test");
        streamBridge.send(
                "output2",
                MessageBuilder.withPayload(badJson).build()
        );
        streamBridge.send(
                "output2",
                MessageBuilder.withPayload(dto).build()
        );
        await()
                .atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> {
                    Assertions.assertTrue(Inputs.INPUT.contains(dto));
                });
    }
}
