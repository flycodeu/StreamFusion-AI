package com.streamfusion.platform.common.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.streamfusion.platform.common.logging.SafeSqlLoggingInterceptor;
import com.streamfusion.platform.common.logging.SqlLoggingProperties;
import com.streamfusion.platform.common.pojo.dto.PageQueryDto;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SqlLoggingProperties.class)
public class MybatisPlusConfiguration {
    @Bean
    MybatisPlusInterceptor mybatisPlusInterceptor() {
        var pagination = new PaginationInnerInterceptor(DbType.MYSQL);
        pagination.setMaxLimit((long) PageQueryDto.MAX_SIZE);
        pagination.setOverflow(false);
        var interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(pagination);
        return interceptor;
    }

    @Bean
    @ConditionalOnProperty(prefix = "platform.logging.sql", name = "enabled", havingValue = "true")
    SafeSqlLoggingInterceptor safeSqlLoggingInterceptor(SqlLoggingProperties properties) {
        return new SafeSqlLoggingInterceptor(properties);
    }
}
