package com.app.service.rest.gameServer.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

/// / ==================================================================================
/// / ИНЖЕНЕРНЫЕ РЕШЕНИЯ В МОДЕЛИ ДАННЫХ:
/// / 1. @Getter/@Setter вместо @Data (защита от потери данных в Hibernate):
/// /    - Новые сущности (где id == null) сравниваются по ссылке в памяти, а не по полям:
/// /      Hibernate не отбросит две разные игры с одинаковым именем и счетом как дубликат.
/// /    - Хеш-код объекта не меняется после сохранения в БД (когда id получает значение)
/// /      и при изменении счета — сущность не «теряется» в Set-коллекциях Hibernate.
/// /
/// / 2. Индексы @Index под ключевые запросы (отказ от Full Table Scan):
/// /    - idx_games_score (score DESC): мгновенно находит общий рекорд (MAX(score)) с вершины
/// /      индекса, не сканируя и не сортируя всю таблицу.
/// /    - idx_games_name_score (name, score DESC): позволяет найти лучший счет игрока за один
/// /      проход по индексу (Index Only Scan), вообще не обращаясь к основной таблице.
/// / ==================================================================================

@Getter
@Setter
@Entity
@Table(
        name = "games",
        indexes = {
                @Index(name = "idx_games_score", columnList = "score DESC"),
                @Index(name = "idx_games_name_score", columnList = "name, score DESC")
        }
)
public class Game {

    // Генератор SEQUENCE с allocationSize = 50 позволяет Hibernate резервировать
    // пачку из 50 ID за один сетевой запрос к PostgreSQL, открывая путь к JDBC Batching
    // (в отличие от IDENTITY, которая отключает пакетную вставку).
    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "games_seq_gen")
    @SequenceGenerator(
            name = "games_seq_gen",
            sequenceName = "games_sequence",
            allocationSize = 50
    )
    @Column(name = "id")
    private Long id;

    @Column(name = "name")
    private String playerName;

    @Column(name = "score")
    private int playerScore;

    public Game() {
    }
}
