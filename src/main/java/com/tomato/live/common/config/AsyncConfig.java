package com.tomato.live.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableAsync;

/**
 * Runs tracking listeners on a separate thread, so a request frees its database
 * connection before the listener asks for one. Off in tests, which expect them inline.
 */
@Configuration
@Profile("!test")
@EnableAsync
public class AsyncConfig {
}
