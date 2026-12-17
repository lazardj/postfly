package org.postfly.common;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Puts {@link ApiParametersInterceptor} in front of every handler of the API. */
@Configuration(proxyBeanMethods = false)
class ApiParametersConfig implements WebMvcConfigurer {

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new ApiParametersInterceptor()).addPathPatterns("/api/**");
    }
}
