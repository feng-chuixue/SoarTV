package com.soartv;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@MapperScan("com.soartv.**.mapper")
@EnableScheduling
public class SoarTvApplication {

    public static void main(String[] args) {
        SpringApplication.run(SoarTvApplication.class, args);
    }
}
