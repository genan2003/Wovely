package com.wovely.media.support;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.wovely.media.security.WebSecurityConfig;

/** Base for media {@code @WebMvcTest} slices with the real security chain. Internal key: {@value #INTERNAL_KEY}. */
@ActiveProfiles("test")
@Import(WebSecurityConfig.class)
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
