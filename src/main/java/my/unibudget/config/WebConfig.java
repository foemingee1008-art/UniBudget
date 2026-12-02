package my.unibudget.config;

import my.unibudget.profile.OnboardingInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final OnboardingInterceptor onboarding;

    public WebConfig(OnboardingInterceptor onboarding) {
        this.onboarding = onboarding;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(onboarding)
                // The JSON API reports 409 ONBOARDING_REQUIRED itself instead of redirecting.
                .excludePathPatterns("/api/**", "/onboarding", "/login", "/signup", "/logout", "/error",
                        "/css/**", "/js/**", "/img/**", "/favicon.ico");
    }
}
