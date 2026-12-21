package com.commerce.archfixtures.notification;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Breaks rule 5: notification uses JPA. */
record UsesJdbcClient(JdbcClient db) {}
