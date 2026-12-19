# Error Handling

The AMPS binder includes several error-handling mechanisms to deal with message processing failures, connection issues, and publishing errors.

## Consumer Error Handling

### Message Conversion Errors

The binder walks the whole exception cause chain, because Spring Integration and Spring Cloud Function wrap and unwrap conversion errors before they reach the binder. A failure caused by the message content itself, where retrying the same bytes can never succeed, is a conversion error:

- **`MessageConversionException`** — thrown when the payload cannot be converted to the expected type.
- **`ClassCastException`** — `[B cannot be cast to...`, when Spring Cloud Function passes the raw `byte[]` payload to the function (e.g. non-JSON content type with a POJO input).
- **Jackson `StreamReadException`** — malformed JSON.
- **Jackson `MismatchedInputException`** — the value can't be assigned to the input type: wrong types, unknown properties (`FAIL_ON_UNKNOWN_PROPERTIES`), invalid nulls, invalid type ids.
- **Jackson `StreamConstraintsException`** — Jackson read constraints such as nesting depth, number or string length.

Both Jackson 3 (`tools.jackson`) and Jackson 2 (`com.fasterxml.jackson`) exceptions are recognized.

By default (`skipConversionErrors: true`) the binder:

1. **Logs** the error (including the original AMPS message data for debugging).
2. **Acknowledges** the message to the AMPS server to prevent redelivery.
3. **Continues** processing subsequent messages.

!!! info "Poison Pill Prevention"
This behavior prevents a single malformed message from blocking the consumer. The message is effectively skipped after logging. If a mapper setting rejects valid messages, tune the mapper — the error log tells which setting.

!!! warning "Known limitation"
A Jackson input exception thrown by the function's own code (e.g. its own `readValue` call) can't be told apart from an input conversion failure, so that message is skipped too.

### Other Processing Errors

Any other failure — business exceptions thrown by the function, Jackson configuration errors such as `InvalidDefinitionException` that would fail every message, output serialization errors, exceptions thrown by the input type's constructor or setters, Spring Cloud Function's JSON collection size limit (`Collection size exceeds the limit of ...`, tune `spring.cloud.function.json.max-collection-size`) — and conversion errors when `skipConversionErrors` is `false`:

1. **Logs** the error (including the original AMPS message data).
2. **Does not acknowledge** the message, so AMPS redelivers it after the queue `LeasePeriod` expires.

!!! warning "Redelivery requires a queue"
Only AMPS queues redeliver unacknowledged messages. With a plain subscription or SOW query, the message is not redelivered. With a small `MaxPerSubscriptionBacklog`, an unacknowledged message blocks the subscription until it succeeds.

### Custom Error Handling

For application-level error handling, use Spring Cloud Stream's standard error channel mechanism:

```java
@ServiceActivator(inputChannel = "orders-in-0.errors")
public void handleError(ErrorMessage errorMessage) {
    log.error("Error processing message: {}", errorMessage.getPayload().getMessage());
}
```

Or the global error channel:

```java
@ServiceActivator(inputChannel = "errorChannel")
public void handleGlobalError(ErrorMessage errorMessage) {
    log.error("Global error: {}", errorMessage.getPayload().getMessage());
}
```

## Producer Error Handling

All publish failures are wrapped in a `MessagingException` and propagated to the caller. Common failure scenarios:

| Scenario                 | Behavior                                                                        |
| ------------------------ | ------------------------------------------------------------------------------- |
| AMPS server unreachable  | `MessagingException` wrapping the connection error                              |
| Publish timeout          | `MessagingException` if the ACK is not received within the configured `timeout` |
| Unsupported payload type | `MessagingException` (only `String` and `byte[]` are supported)                 |

## Connection Error Handling

### HA Client Reconnection

The AMPS `HAClient` handles connection failures automatically:

- **`ExponentialDelayStrategy`** — Reconnection delay starts small and doubles on each failure, up to `maxReconnectTime`.
- **`DefaultServerChooser`** — Cycles through all configured broker URLs until one is available.
- **Heartbeat detection** — Stale connections are detected via the `heartBeatInterval` heartbeat, triggering automatic reconnection.

### Failed Writes

A `FailedWriteHandler` is registered on each AMPS connection. When the server cannot persist a message (e.g., SOW key violation), the handler logs the failure details. The message remains in the publish store for potential replay.

### Connection Close

During shutdown, the binder:

1. Calls `publishFlush()` with a 30-second timeout to ensure all outgoing messages are delivered.
2. Calls `flushAcks()` to send any pending acknowledgments.
3. Closes the connection.

Exceptions during `publishFlush()` and `flushAcks()` are **silently swallowed** to ensure a clean shutdown. Any data loss in this scenario is logged.

## Error Summary

| Layer      | Error Type                 | Handling                        |
| ---------- | -------------------------- | ------------------------------- |
| Consumer   | Message conversion failure | Log, ACK, skip (configurable)   |
| Consumer   | Other processing error     | Log, no ACK, queue redelivers   |
| Consumer   | Application error          | Spring error channel            |
| Producer   | Publish failure            | `MessagingException` propagated |
| Connection | Server unavailable         | HA Client auto-reconnect        |
| Connection | Failed write               | Logged via `FailedWriteHandler` |
| Connection | Shutdown errors            | Silently swallowed, logged      |
