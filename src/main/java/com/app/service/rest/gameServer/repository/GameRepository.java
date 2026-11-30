package com.app.service.rest.gameServer.repository;

import com.app.service.rest.gameServer.model.Game;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface GameRepository extends JpaRepository<Game, Long> {

    // ИНЖЕНЕРНОЕ РЕШЕНИЕ (SQL Bulk Delete вместо Derived Query):
    // Стандартный deleteByPlayerName в Spring Data сначала делает SELECT всех записей,
    // загружает их в Persistence Context Hibernate и удаляет поштучно (1 + N запросов).
    // Прямой JPQL DELETE схлопывает операцию в один атомарный SQL-запрос в обход кэша L1.
    @Modifying
    @Query("DELETE FROM Game g WHERE g.playerName = :name")
    int deleteByPlayerName(@Param("name") String name);

    // ИНЖЕНЕРНОЕ РЕШЕНИЕ (Поиск абсолютного чемпиона через Index Scan + LIMIT 1):
    // Spring Data транслирует имя метода в SQL: SELECT ... FROM games ORDER BY score DESC LIMIT 1.
    // Благодаря индексу idx_games_score (score DESC), PostgreSQL мгновенно снимает первую запись
    // с вершины B-Tree индекса без сортировки всей таблицы (Sort) и выгрузки лишних строк в RAM.
    // Возврат Optional<Game> безопасно обрабатывает пустую таблицу при первом запуске.
    Optional<Game> findFirstByOrderByPlayerScoreDesc();

    // Агрегация на стороне PostgreSQL: по сети передаются 4 байта (Integer) вместо всей таблицы
    @Query("SELECT MAX(g.playerScore) FROM Game g")
    Integer findMaxScore();

    @Query("SELECT MAX(g.playerScore) FROM Game g WHERE g.playerName = :playerName")
    Integer findMaxScoreByPlayerName(@Param("playerName") String playerName);

    // ИНЖЕНЕРНОЕ РЕШЕНИЕ (Двухэтапная выборка лидерборда):
    // Внутренний запрос с PostgreSQL DISTINCT ON (name) берет строго лучший результат
    // каждого игрока (обязательна сортировка по name первым столбцом).
    // Внешний запрос сортирует полученные рекорды по убыванию очков (score DESC)
    // и отсекает ТОП-100, защищая память JVM от бесконтрольного роста таблицы.
    @Query(value = """
            SELECT * FROM (
                SELECT DISTINCT ON (name) id, name, score
                FROM games
                ORDER BY name, score DESC
            ) sub
            ORDER BY score DESC
            LIMIT 100
            """, nativeQuery = true)
    List<Game> findAllBestResultsNative();

    // Легкий COUNT(*) на стороне СУБД вместо выгрузки списка игр и вызова .size()
    long countByPlayerName(String playerName);
}
