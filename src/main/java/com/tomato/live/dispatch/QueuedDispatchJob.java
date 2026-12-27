package com.tomato.live.dispatch;

public record QueuedDispatchJob(String recordId, DispatchJob job) {
}
