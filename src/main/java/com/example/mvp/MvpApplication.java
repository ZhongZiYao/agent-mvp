package com.example.mvp;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 启动类。
 *
 * <p>{@code scanBasePackages} 指向 {@code com.example.mvp}，扫本模块下的
 * {@code @Component} / {@code @Configuration} —— 对照 customer_work：那边是 starter 用
 * {@code @AutoConfiguration} + {@code AutoConfiguration.imports} 声明，
 * 本 MVP 刻意用最朴素的包扫描，把「Spring 怎么发现 Bean」这层也看清。</p>
 *
 * <h3>★ 站 7：{@code @MapperScan}</h3>
 * <p>MyBatis-Plus 的 Mapper 是<b>接口</b>，它<b>不是</b> Spring 的
 * {@code @Component}/{@code @Service} —— <b>普通包扫描扫不到接口</b>。</p>
 *
 * <p>⚠️ <b>漏了它的症状</b>：应用能启动，但注入 Mapper 时报
 * {@code No qualifying bean of type 'OrderMapper'}，
 * 而 Mapper 上的 {@code @Mapper} 注解<b>只有在 {@code @MapperScan} 或
 * {@code MapperScannerConfigurer} 下才生效</b>
 * （Spring Boot 的 {@code MybatisPlusAutoConfiguration} 默认只扫
 * {@code @Mapper} 标注的接口，<b>前提是 auto-configuration 的 scan 生效</b>）。</p>
 */
@SpringBootApplication(scanBasePackages = "com.example.mvp")
@MapperScan("com.example.mvp.dao.mapper")
public class MvpApplication {

    public static void main(String[] args) {
        SpringApplication.run(MvpApplication.class, args);
    }
}
