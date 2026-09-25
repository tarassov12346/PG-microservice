package com.app.service.rest.gameServer.configuration;

import lombok.extern.slf4j.Slf4j;
import net.devh.boot.grpc.server.serverfactory.GrpcServerConfigurer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.Executors;

@Configuration
@Slf4j // 👈 Добавляем логгер через Lombok
public class GrpcLoomConfig {
    @Bean
    @ConditionalOnProperty(name = "spring.threads.virtual.enabled", havingValue = "true")
    public GrpcServerConfigurer grpcVirtualThreadsConfigurer() {
        // 🎯 ВПЕНДЮРИВАЕМ МАРКИРОВКУ СЮДА:
        log.info("🚀🚀🚀 [GAME-SERVER v2.0] КОНТЕЙНЕР УСПЕШНО ОБНОВЛЕН! gRPC переведен на виртуальные потоки Loom.");
        // Заставляем gRPC сервер обрабатывать каждый запрос в новом виртуальном потоке
        return serverBuilder -> serverBuilder.executor(Executors.newVirtualThreadPerTaskExecutor());
    }
}
