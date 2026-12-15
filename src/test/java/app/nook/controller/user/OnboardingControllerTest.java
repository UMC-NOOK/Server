package app.nook.controller.user;

import app.nook.global.common.AbstractWebMvcRestDocsTests;
import app.nook.global.common.security.WithCustomUser;
import app.nook.global.config.WebSecurityConfig;
import app.nook.global.docs.ApiResponseSnippet;
import app.nook.user.controller.OnboardingController;
import app.nook.user.dto.OnboardingDto;
import app.nook.user.filter.JwtExceptionFilter;
import app.nook.user.filter.JwtFilter;
import app.nook.user.service.OnboardingService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.springframework.restdocs.mockmvc.RestDocumentationRequestBuilders.get;
import static org.springframework.restdocs.mockmvc.RestDocumentationRequestBuilders.post;
import static org.springframework.restdocs.mockmvc.RestDocumentationRequestBuilders.patch;
import static org.springframework.restdocs.payload.PayloadDocumentation.fieldWithPath;
import static org.springframework.restdocs.payload.PayloadDocumentation.requestFields;
import static org.springframework.restdocs.payload.PayloadDocumentation.responseFields;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(
        controllers = OnboardingController.class,
        excludeFilters = @ComponentScan.Filter(
                type = FilterType.ASSIGNABLE_TYPE,
                classes = {
                        WebSecurityConfig.class,
                        JwtFilter.class,
                        JwtExceptionFilter.class
                }
        )
)
public class OnboardingControllerTest extends AbstractWebMvcRestDocsTests {

    @MockitoBean
    private OnboardingService onboardingService;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @WithCustomUser
    @DisplayName("온보딩 완료 성공")
    void 온보딩완료_성공() throws Exception {
        LocalDateTime completedAt = LocalDateTime.of(2026, 3, 8, 12, 0, 0);
        OnboardingDto.CompleteResponse response =
                new OnboardingDto.CompleteResponse(true, "에세이", completedAt);

        given(onboardingService.completeOnboarding(anyLong(), any())).willReturn(response);

        mockMvc.perform(post("/api/v1/users/me/onboarding/complete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "goal", 120,
                                "nickname", "nick01",
                                "categories", List.of("에세이"),
                                "profileImageKey", "profile/users/1/profile.png"
                        )))
                        .header(AUTH_HEADER, AUTH_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.onboardingCompleted").value(true))
                .andExpect(jsonPath("$.result.preferredCategory").value("에세이"))
                .andDo(documentWithAuth(
                        "{class-name}/{method-name}",
                        requestFields(
                                fieldWithPath("goal").description("독서 목표 권수 (1~9999)"),
                                fieldWithPath("nickname").description("닉네임 (공백 포함 1~10자, 영문·숫자·한글·공백만 허용, 앞뒤 공백 불가)"),
                                fieldWithPath("categories").description("선호 카테고리 (1~2개)"),
                                fieldWithPath("profileImageKey").description("프로필 이미지 key").optional()
                        ),
                        responseFields(
                                ApiResponseSnippet.withResult(
                                        fieldWithPath("result.onboardingCompleted").description("온보딩 완료 여부"),
                                        fieldWithPath("result.preferredCategory").description("저장된 선호 카테고리"),
                                        fieldWithPath("result.completedAt").description("온보딩 완료 시각")
                                )
                        )
                ));
    }

    @Test
    @WithCustomUser
    @DisplayName("온보딩 완료 실패 - goal 범위 초과")
    void 온보딩완료_실패_goal범위초과() throws Exception {
        mockMvc.perform(post("/api/v1/users/me/onboarding/complete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "goal", 10000,
                                "nickname", "nick01",
                                "categories", List.of("에세이")
                        )))
                        .header(AUTH_HEADER, AUTH_TOKEN))
                .andExpect(status().isBadRequest());
    }

    @Test
    @WithCustomUser
    @DisplayName("온보딩 완료 실패 - categories 누락")
    void 온보딩완료_실패_categories누락() throws Exception {
        mockMvc.perform(post("/api/v1/users/me/onboarding/complete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"goal":100,"nickname":"nick01"}
                                """)
                        .header(AUTH_HEADER, AUTH_TOKEN))
                .andExpect(status().isBadRequest());
    }

    @Test
    @WithCustomUser
    @DisplayName("온보딩 상태 조회 성공")
    void 온보딩상태_조회_성공() throws Exception {
        LocalDateTime completedAt = LocalDateTime.of(2026, 3, 8, 13, 0, 0);
        OnboardingDto.StatusResponse response = new OnboardingDto.StatusResponse(false, completedAt);
        given(onboardingService.getOnboardingStatus(anyLong())).willReturn(response);

        mockMvc.perform(get("/api/v1/users/me/onboarding/status")
                        .header(AUTH_HEADER, AUTH_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.needsOnboarding").value(false))
                .andDo(documentWithAuth(
                        "{class-name}/{method-name}",
                        responseFields(
                                ApiResponseSnippet.withResult(
                                        fieldWithPath("result.needsOnboarding").description("온보딩 필요 여부"),
                                        fieldWithPath("result.completedAt").description("온보딩 완료 시각")
                                )
                        )
                ));
    }

    @Test
    @WithCustomUser
    @DisplayName("독서 목표 조회 성공")
    void 독서목표_조회_성공() throws Exception {
        OnboardingDto.GoalResponse response = new OnboardingDto.GoalResponse((short) 100, 73, 27);
        given(onboardingService.getGoal(anyLong())).willReturn(response);

        mockMvc.perform(get("/api/v1/users/me/onboarding/goal")
                        .header(AUTH_HEADER, AUTH_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.goal").value(100))
                .andExpect(jsonPath("$.result.remainingCount").value(73))
                .andExpect(jsonPath("$.result.progressPercent").value(27))
                .andDo(documentWithAuth(
                        "{class-name}/{method-name}",
                        responseFields(
                                ApiResponseSnippet.withResult(
                                        fieldWithPath("result.goal").description("독서 목표 권수"),
                                        fieldWithPath("result.remainingCount").description("남은 권수"),
                                        fieldWithPath("result.progressPercent").description("독서 목표 진행률(0~100)")
                                )
                        )
                ));
    }

    @Test
    @WithCustomUser
    @DisplayName("독서 목표 수정 성공")
    void 독서목표_수정_성공() throws Exception {
        OnboardingDto.GoalUpdateResponse response = new OnboardingDto.GoalUpdateResponse((short) 120);
        given(onboardingService.updateGoal(anyLong(), any())).willReturn(response);

        mockMvc.perform(patch("/api/v1/users/me/onboarding/goal")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("goal", 120)))
                        .header(AUTH_HEADER, AUTH_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.goal").value(120))
                .andDo(documentWithAuth(
                        "{class-name}/{method-name}",
                        requestFields(
                                fieldWithPath("goal").description("수정할 목표 권수 (1~9999)")
                        ),
                        responseFields(
                                ApiResponseSnippet.withResult(
                                        fieldWithPath("result.goal").description("수정된 목표 권수")
                                )
                        )
                ));
    }

    @Test
    @WithCustomUser
    @DisplayName("독서 목표 수정 실패 - goal 0")
    void 독서목표_수정_실패_goal0() throws Exception {
        mockMvc.perform(patch("/api/v1/users/me/onboarding/goal")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("goal", 0)))
                        .header(AUTH_HEADER, AUTH_TOKEN))
                .andExpect(status().isBadRequest());
    }

    @Test
    @WithCustomUser
    @DisplayName("독서 목표 수정 실패 - goal 범위 초과")
    void 독서목표_수정_실패_goal범위초과() throws Exception {
        mockMvc.perform(patch("/api/v1/users/me/onboarding/goal")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("goal", 10000)))
                        .header(AUTH_HEADER, AUTH_TOKEN))
                .andExpect(status().isBadRequest());
    }

    @Test
    @WithCustomUser
    @DisplayName("온보딩 완료와 독서 목표 수정은 최댓값 9999를 허용한다")
    void 독서목표_최댓값_허용() throws Exception {
        mockMvc.perform(post("/api/v1/users/me/onboarding/complete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "goal", 9999,
                                "nickname", "nick01",
                                "categories", List.of("에세이")
                        )))
                        .header(AUTH_HEADER, AUTH_TOKEN))
                .andExpect(status().isOk());

        mockMvc.perform(patch("/api/v1/users/me/onboarding/goal")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("goal", 9999)))
                        .header(AUTH_HEADER, AUTH_TOKEN))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("인증 없음 - 온보딩 완료 401")
    void 인증없음_complete_401() throws Exception {
        mockMvc.perform(post("/api/v1/users/me/onboarding/complete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"goal":100,"nickname":"nick01","categories":["에세이"]}
                                """))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("인증 없음 - 상태 조회 401")
    void 인증없음_status_401() throws Exception {
        mockMvc.perform(get("/api/v1/users/me/onboarding/status"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("인증 없음 - 목표 조회 401")
    void 인증없음_goal_get_401() throws Exception {
        mockMvc.perform(get("/api/v1/users/me/onboarding/goal"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("인증 없음 - 목표 수정 401")
    void 인증없음_goal_patch_401() throws Exception {
        mockMvc.perform(patch("/api/v1/users/me/onboarding/goal")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("goal", 100))))
                .andExpect(status().isUnauthorized());
    }
}
