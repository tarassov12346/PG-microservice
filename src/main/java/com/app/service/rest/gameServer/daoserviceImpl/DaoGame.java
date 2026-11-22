package com.app.service.rest.gameServer.daoserviceImpl;

import com.app.service.rest.gameServer.daoservice.DaoGameService;
import com.app.service.rest.gameServer.model.Game;
import com.app.service.rest.gameServer.repository.GameRepository;
import com.github.benmanes.caffeine.cache.Cache;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Objects;

@Slf4j
@Service
public class DaoGame implements DaoGameService {

    private static final String KEY_TOP_RECORDS = "topRecords";
    private static final String KEY_BEST_PLAYER = "player";
    private static final String KEY_BEST_SCORE = "score";

    private final GameRepository gameRepository;
    private final CacheManager cacheManager;

    // Нативные, неблокирующие кэш-контуры Caffeine в обход прокси Spring Cache
    private Cache<String, Object> bestResultCache;
    private Cache<String, Object> gamesCache;
    private Cache<String, Object> playerStatsCache;

    public DaoGame(GameRepository gameRepository, CacheManager cacheManager) {
        this.gameRepository = gameRepository;
        this.cacheManager = cacheManager;
    }

    // ==================================================================================
    // ПОЧЕМУ @PostConstruct + .getNativeCache():
    // 1. В конструкторе целевые контуры ("best_result", "games", "player_stats") внутри
    //    CacheManager еще не проинициализированы настройками из game-server.properties.
    // 2. Аннотация @PostConstruct гарантирует готовность CacheManager и безопасное
    //    извлечение нативных объектов Caffeine без регистрации их как отдельных бинов.
    // ==================================================================================
    @PostConstruct
    @SuppressWarnings("unchecked")
    public void initCaffeineCaches() {
        this.bestResultCache = (Cache<String, Object>)
                Objects.requireNonNull(cacheManager.getCache("best_result")).getNativeCache();
        this.gamesCache = (Cache<String, Object>)
                Objects.requireNonNull(cacheManager.getCache("games")).getNativeCache();
        this.playerStatsCache = (Cache<String, Object>)
                Objects.requireNonNull(cacheManager.getCache("player_stats")).getNativeCache();

        log.info("🚀 Lock-Free Caffeine кэши (best_result, games, player_stats) успешно интегрированы в обход ConcurrentHashMap.compute()");
    }

    @Override
    @Transactional
    public void recordScore(Game game) {
        log.info("💾 [DB WRITE] Сохранение результата {} для игрока '{}' в потоке: {}",
                game.getPlayerScore(), game.getPlayerName(), Thread.currentThread());
        gameRepository.save(game);
        evictCachesAfterCommit(game.getPlayerName());
    }

    // ==================================================================================
    // ПАТТЕРН CHECK-THEN-ACT (getIfPresent + SQL I/O + put):
    // Декларативный @Cacheable и cache.get() используют ConcurrentHashMap.compute(),
    // который удерживает монитор synchronized на время сетевого запроса в PostgreSQL,
    // провоцируя Thread Pinning в Java 21.
    // Разделение на неблокирующее чтение, свободный сетевой I/O и CAS-запись .put()
    // полностью исключает пиннинг (осознанный компромисс с Thundering Herd до Java 25).
    // ==================================================================================
    @Override
    @SuppressWarnings("unchecked")
    public List<Game> getAllGames() {
        List<Game> cached = (List<Game>) gamesCache.getIfPresent(KEY_TOP_RECORDS);
        if (cached != null) {
            log.info("⚡ [CACHE HIT] Лидерборд (topRecords) взят из Caffeine ({} записей)", cached.size());
            return cached;
        }
        log.info("🔍 [CACHE MISS] Загрузка лидерборда из PostgreSQL в потоке: {}", Thread.currentThread());
        List<Game> fresh = gameRepository.findAllBestResultsNative();
        gamesCache.put(KEY_TOP_RECORDS, fresh);
        return fresh;
    }

    @Override
    public int getPlayerBestScore(String playerName) {
        String key = playerName + "_best";
        Integer cached = (Integer) playerStatsCache.getIfPresent(key);
        if (cached != null) {
            log.info("⚡ [CACHE HIT] Лучший счет '{}' взят из Caffeine: {}", playerName, cached);
            return cached;
        }
        log.info("🔍 [CACHE MISS] Запрос MAX(score) для '{}' из БД в потоке: {}", playerName, Thread.currentThread());
        Integer maxScore = gameRepository.findMaxScoreByPlayerName(playerName);
        int result = maxScore != null ? maxScore : 0;
        playerStatsCache.put(key, result);
        return result;
    }

    @Override
    public int getPlayerAttemptsNumber(String playerName) {
        String key = playerName + "_attempts";
        Integer cached = (Integer) playerStatsCache.getIfPresent(key);
        if (cached != null) {
            log.info("⚡ [CACHE HIT] Кол-во попыток '{}' взято из Caffeine: {}", playerName, cached);
            return cached;
        }
        log.info("🔍 [CACHE MISS] Запрос COUNT(*) для '{}' из БД в потоке: {}", playerName, Thread.currentThread());
        int result = (int) gameRepository.countByPlayerName(playerName);
        playerStatsCache.put(key, result);
        return result;
    }

    @Override
    @Transactional
    public Long deleteByName(String name) {
        log.info("🗑️ [DB DELETE] Удаление всех игр игрока '{}' в потоке: {}", name, Thread.currentThread());
        long deleted = gameRepository.deleteByPlayerName(name);
        evictCachesAfterCommit(name);
        log.info("🗑️ [DB DELETE] Удалено записей: {}", deleted);
        return deleted;
    }

    @Override
    public String getBestPlayer() {
        String cached = (String) bestResultCache.getIfPresent(KEY_BEST_PLAYER);
        if (cached != null) {
            log.info("⚡ [CACHE HIT] Лидер рейтинга взят из Caffeine: {}", cached);
            return cached;
        }
        log.info("🔍 [CACHE MISS] Запрос лидера рейтинга из БД в потоке: {}", Thread.currentThread());
        String bestPlayer = gameRepository.findFirstByOrderByPlayerScoreDesc()
                .map(Game::getPlayerName)
                .orElse("To be seen yet!");
        bestResultCache.put(KEY_BEST_PLAYER, bestPlayer);
        return bestPlayer;
    }

    @Override
    public int getBestScore() {
        Integer cached = (Integer) bestResultCache.getIfPresent(KEY_BEST_SCORE);
        if (cached != null) {
            log.info("⚡ [CACHE HIT] Абсолютный рекорд взят из Caffeine: {}", cached);
            return cached;
        }
        log.info("🔍 [CACHE MISS] Запрос абсолютного рекорда из БД в потоке: {}", Thread.currentThread());
        Integer maxScore = gameRepository.findMaxScore();
        int result = maxScore != null ? maxScore : 0;
        bestResultCache.put(KEY_BEST_SCORE, result);
        return result;
    }

    // ==================================================================================
    // ТРАНЗАКЦИОННЫЙ БАРЬЕР (afterCommit) И ТОЧЕЧНАЯ ИНВАЛИДАЦИЯ:
    // 1. Вместо коврового @CacheEvict(allEntries = true), вызывающего блокирующий
    //    ConcurrentHashMap.clear(), удаляются только затронутые ключи через invalidate().
    // 2. Сброс выполняется строго в afterCommit(): если очистить кэш до коммита БД,
    //    соседний виртуальный поток успеет прочитать старые данные и закэшировать их.
    // ==================================================================================
    private void evictCachesAfterCommit(String playerName) {
        Runnable evictAction = () -> {
            gamesCache.invalidate(KEY_TOP_RECORDS);
            bestResultCache.invalidateAll(List.of(KEY_BEST_PLAYER, KEY_BEST_SCORE));
            playerStatsCache.invalidateAll(List.of(
                    playerName + "_best",
                    playerName + "_attempts"
            ));
            log.info("🧹 [CACHE EVICT afterCommit] Точечно очищены ключи для '{}' и глобальные рекорды", playerName);
        };

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evictAction.run();
                }
            });
        } else {
            evictAction.run();
        }
    }
}
