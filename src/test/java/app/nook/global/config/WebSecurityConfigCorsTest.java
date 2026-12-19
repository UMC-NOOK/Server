package app.nook.global.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.filter.CorsFilter;
import org.springframework.mock.web.MockFilterChain;

import static org.assertj.core.api.Assertions.assertThat;

class WebSecurityConfigCorsTest {

    @Test
    @DisplayName("포커스 진행 권한 헤더를 쓰는 사전 요청을 허용한다")
    void allowsFocusRunSessionHeader() throws Exception {
        CorsFilter filter = new CorsFilter(
                new WebSecurityConfig(null, null, null, null).corsConfigurationSource());
        MockHttpServletRequest request = new MockHttpServletRequest("OPTIONS", "/api/v1/focuses/active");
        request.addHeader(HttpHeaders.ORIGIN, "https://booknook.page");
        request.addHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET");
        request.addHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization, x-focus-run-session-id");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS))
                .containsIgnoringCase("X-Focus-Run-Session-Id");
    }
}
