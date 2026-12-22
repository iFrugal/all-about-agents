package com.lazydevs.agents.server.api;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The canary scheduler runs only in the server process, never inside a one-shot CLI command. */
@Configuration
@ConditionalOnWebApplication
@EnableScheduling
public class SchedulingConfig {}
