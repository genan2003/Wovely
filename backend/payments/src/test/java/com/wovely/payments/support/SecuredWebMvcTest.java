package com.wovely.payments.support;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.wovely.payments.security.WebSecurityConfig;
import com.wovely.payments.services.LedgerService;

/** Base for payments {@code @WebMvcTest} slices with the real security chain and a mocked ledger. */
@ActiveProfiles("test")
@Import(WebSecurityConfig.class)
public abstract class SecuredWebMvcTest {

    protected static final String AUTH = "Authorization";
    protected static final String INTERNAL_HEADER = "X-Internal-Api-Key";
    protected static final String INTERNAL_KEY = "test-internal-key";

    @Autowired
    protected MockMvc mvc;

    @MockitoBean
    protected LedgerService ledger;

    protected static String bearer(String token) {
        return TestTokens.bearer(token);
    }
}
