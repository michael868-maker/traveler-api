package com.traveler.traveler_api.shard;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class ShardWebConfig implements WebMvcConfigurer {

    private final ShardInterceptor shardInterceptor;

    public ShardWebConfig(ShardInterceptor shardInterceptor){
        this.shardInterceptor = shardInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry){
        registry.addInterceptor(shardInterceptor).addPathPatterns("/api/**");
    }
}
