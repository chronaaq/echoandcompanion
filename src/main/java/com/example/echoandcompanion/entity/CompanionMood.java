package com.example.echoandcompanion.entity;

/**
 * Настроение спутника.
 *
 * Хранится в синхронизируемых данных сущности как число (ordinal),
 * чтобы клиент и сервер видели одинаковое состояние.
 */
public enum CompanionMood
{
    /** Спокоен — обычное состояние. */
    CALM,

    /** Тревожится — узнал о чём-то плохом, но ещё не злится. */
    ANXIOUS,

    /** Обижен — доверие упало ниже 30. */
    OFFENDED,

    /** Счастлив — доверие выросло выше 70. */
    HAPPY,

    /** Замкнут (закрылся) — в этом состоянии не ходит за игроком. */
    WITHDRAWN;

    /**
     * Безопасно переводит число (например, из NBT) в значение enum.
     * Если число вне диапазона (битые данные) — возвращает CALM.
     *
     * @param ordinal порядковый номер константы (0..4)
     * @return настроение; никогда не null
     */
    public static CompanionMood fromOrdinal(int ordinal)
    {
        CompanionMood[] values = values();
        if (ordinal < 0 || ordinal >= values.length)
        {
            return CALM;
        }
        return values[ordinal];
    }
}
