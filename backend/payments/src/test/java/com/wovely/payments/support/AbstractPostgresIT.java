package com.wovely.payments.support;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import com.wovely.payments.services.ImportService;

/**
 * Full context on a real PostgreSQL, the same image as docker-compose. One container per JVM; the ledger can't be
 * emptied between tests (that is the point of it), so every test uses its own user and order ids.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class AbstractPostgresIT {

    public static final String IMAGE = "postgres:18.7-alpine";

    @ServiceConnection
    protected static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(IMAGE);

    /** Core's refund and payout instructions; same version as docker-compose. */
    @ServiceConnection
    protected static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.4.0-management-alpine");

    static {
        POSTGRES.start();
        RABBIT.start();
    }

    @Autowired
    private ImportService imports;

    /** A new ledger is closed until the old wallets are in; here there are none. */
    @BeforeEach
    void openTheLedger() {
        if (!imports.start()) {
            imports.finish();
        }
    }
}
