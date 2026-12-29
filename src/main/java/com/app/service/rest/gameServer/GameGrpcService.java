package com.app.service.rest.gameServer;

import com.app.service.grpc.*;
import com.app.service.rest.gameServer.daoservice.DaoGameService;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.devh.boot.grpc.server.service.GrpcService;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@GrpcService
@Slf4j
@RequiredArgsConstructor
public class GameGrpcService extends GameIntegrationServiceGrpc.GameIntegrationServiceImplBase {

    private final DaoGameService daoGameService;

    // ИНЖЕНЕРНОЕ РЕШЕНИЕ (Защита от побега в ForkJoinPool.commonPool):
    // Вызов CompletableFuture.supplyAsync(task) БЕЗ экзекьютора отправляет задачи
    // в системный пул ОС (commonPool), размер которого ограничен ядрами CPU.
    // Внедрение управляемого Spring Boot бина applicationTaskExecutor (при включенном
    // spring.threads.virtual.enabled=true) гарантирует, что все параллельные подзапросы
    // выполнятся на виртуальных потоках Project Loom, а его жизненный цикл закроет сам Spring.
    private final Executor applicationTaskExecutor;

    @Override
    public void getGameScore(PlayerRequest request, StreamObserver<GameScoreResponse> responseObserver) {
        log.info("🛰️ ПОЛУЧЕН gRPC ЗАПРОС getGameScore ДЛЯ: {}", request.getPlayerName());
        String name = request.getPlayerName();

        try {
            //в CompletableFuture идеально supplyAsync для таких задач как получение данных: сходить по gRPC/HTTP за DTO, достать запись из базы, посчитать формулу
            // Запускаем 4 независимых запроса параллельно на виртуальных потоках Loom
            // CompletableFuture.supplyAsync(supplier) по умолчанию использует
            // общий пул тяжелых системных потоков (ForkJoinPool.commonPool()),
            // но если передать в него второй аргумент — Executors.newVirtualThreadPerTaskExecutor(),
            // задача гарантированно запустится в виртуальном потоке Project Loom и не «утечет» в системный пул.
            var bestPlayerFuture = CompletableFuture.supplyAsync(daoGameService::getBestPlayer, applicationTaskExecutor);
            var bestScoreFuture = CompletableFuture.supplyAsync(daoGameService::getBestScore, applicationTaskExecutor);
            var playerBestFuture = CompletableFuture.supplyAsync(() -> daoGameService.getPlayerBestScore(name), applicationTaskExecutor);
            var playerAttemptsFuture = CompletableFuture.supplyAsync(() -> daoGameService.getPlayerAttemptsNumber(name), applicationTaskExecutor);

            // Ожидание на виртуальном потоке не блокирует carrier thread ОС
            // Барьер синхронизации (allOf): фиксирует единую точку ожидания всей параллельной пачки.
            CompletableFuture.allOf(bestPlayerFuture, bestScoreFuture, playerBestFuture, playerAttemptsFuture).join();

            GameScoreResponse response = GameScoreResponse.newBuilder()
                    .setBestPlayer(bestPlayerFuture.join())
                    .setBestScore(bestScoreFuture.join())
                    .setPlayerBestScore(playerBestFuture.join())
                    .setPlayerAttemptsNumber(playerAttemptsFuture.join())
                    .build();

            responseObserver.onNext(response);
            responseObserver.onCompleted();
        } catch (Exception e) {
            log.error("❌ Ошибка при параллельном сборе статистики: {}", e.getMessage());
            responseObserver.onError(Status.INTERNAL
                    .withDescription("Failed to fetch player stats")
                    .withCause(e)
                    .asRuntimeException());
        }
    }

    @Override
    public void getAllGames(Empty request, StreamObserver<AllGamesResponse> responseObserver) {
        log.info("🛰️ gRPC СЕРВЕР: Получен запрос на весь список игр (getAllGames)");
        try {
            var allGamesFromDb = daoGameService.getAllGames();

            List<GameResponse> protoGames = allGamesFromDb.stream()
                    .map(game -> GameResponse.newBuilder()
                            .setId(game.getId())
                            .setPlayerName(game.getPlayerName())
                            .setPlayerScore(game.getPlayerScore())
                            .build())
                    .toList();

            AllGamesResponse response = AllGamesResponse.newBuilder()
                    .addAllGames(protoGames)
                    .build();

            log.info("🛰️ gRPC СЕРВЕР: Отправляем {} записей", protoGames.size());
            responseObserver.onNext(response);
            responseObserver.onCompleted();
        } catch (Exception e) {
            log.error("❌ Ошибка на gRPC сервере: {}", e.getMessage());
            responseObserver.onError(Status.INTERNAL
                    .withDescription("Failed to fetch leaderboard")
                    .withCause(e)
                    .asRuntimeException());
        }
    }

    @Override
    public void doRecord(GameRecordRequest request, StreamObserver<Empty> responseObserver) {
        log.info("📥 gRPC СЕРВЕР: Пишем рекорд {} для {}", request.getPlayerScore(), request.getPlayerName());
        try {
            var game = new com.app.service.rest.gameServer.model.Game();
            game.setPlayerName(request.getPlayerName());
            game.setPlayerScore(request.getPlayerScore());

            daoGameService.recordScore(game);

            responseObserver.onNext(Empty.newBuilder().build());
            responseObserver.onCompleted();
        } catch (Exception e) {
            log.error("❌ Ошибка при записи счета: {}", e.getMessage());
            // Обязательно возвращаем статус ошибки в gRPC, иначе клиент зависнет до таймаута
            responseObserver.onError(Status.INTERNAL
                    .withDescription("Failed to record game score")
                    .withCause(e)
                    .asRuntimeException());
        }
    }
}
