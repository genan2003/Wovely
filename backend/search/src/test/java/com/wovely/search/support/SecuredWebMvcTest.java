package com.wovely.search.support;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.wovely.search.exception.SearchExceptionHandler;
import com.wovely.search.security.WebSecurityConfig;

/** Base for search {@code @WebMvcTest} slices with the real security chain. Internal key: {@value #INTERNAL_KEY}. */
@ActiveProfiles("test")
@Import({ WebSecurityConfig.class, SearchExceptionHandler.class })
public abstract class SecuredWebMvcTest {

    protected static final String AUTH = "Authorization";
    protected static final String INTERNAL_HEADER = "X-Internal-Api-Key";
    protected static final String INTERNAL_KEY = "test-internal-key";

    @Autowired
    protected MockMvc mvc;

    protected static String bearer(String token) {
        return TestTokens.bearer(token);
    }
}
