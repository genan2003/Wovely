package com.wovely.notifications.support;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.wovely.notifications.security.WebSecurityConfig;

/** Base for notifications {@code @WebMvcTest} slices with the real security chain. */
@ActiveProfiles("test")
@Import(WebSecurityConfig.class) // errors, CORS and correlation id come from wovely-common
public abstract class SecuredWebMvcTest {

    protected static final String AUTH = "Authorization";

    @Autowired
    protected MockMvc mvc;

    protected static String bearer(String token) {
        return TestTokens.bearer(token);
    }
}
