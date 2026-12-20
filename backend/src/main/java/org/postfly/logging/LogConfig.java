package org.postfly.logging;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * The form of the log, which every instance checks when it starts, and the ids that the requests of
 * the API put into the {@link LogContext}.
 */
@Configuration(proxyBeanMethods = false)
class LogConfig implements WebMvcConfigurer {

    /**
     * {@link LogFormatPostProcessor} has turned the JSON log on already, if it was asked for. This
     * stops the start for a value that is no form of the log, once the log can say so.
     *
     * @throws InvalidLogFormatException if the value is no form of the log
     */
    @Bean
    LogFormat logFormat(@Value("${" + LogFormat.PROPERTY + ":text}") String setting) {
        return LogFormat.parse(setting);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new LogContextInterceptor()).addPathPatterns("/api/**");
    }
}
