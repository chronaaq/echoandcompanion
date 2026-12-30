package com.example.echoandcompanion.core;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Единая очередь сообщений в чат для каждого игрока.
 *
 * Зачем это нужно:
 *  - несколько систем мода могут сработать в один тик (квест, слух, реплика
 *    спутника, подсказка) — без очереди все сообщения слипаются в кучу;
 *  - очередь отправляет не больше одного сообщения раз в 30 тиков (1.5 сек),
 *    поэтому игрок успевает прочитать каждое;
 *  - мелкие уведомления можно отправлять в action bar (строка над хотбаром)
 *    через {@link #actionBar(ServerPlayer, String)} — они не засоряют чат.
 *
 * Очередь хранится в статических Map по UUID игрока, поэтому доступна из
 * любого обработчика без создания экземпляра. Тик очереди вызывается из
 * CompanionTickHandler каждый тик для каждого серверного мира.
 */
public final class ChatQueue
{
    /** Интервал между сообщениями одному игроку: 30 тиков = 1.5 секунды. */
    private static final long MESSAGE_INTERVAL_TICKS = 30L;

    /** Максимум сообщений в очереди: при переполнении остаются первые 5 и последнее. */
    private static final int MAX_QUEUE_SIZE = 6;

    /** Очереди сообщений игроков (UUID -> очередь текстов). */
    private static final Map<UUID, Deque<String>> QUEUES = new HashMap<>();

    /** Время (gameTime), раньше которого следующее сообщение игроку не отправить. */
    private static final Map<UUID, Long> NEXT_SEND_TIME = new HashMap<>();

    /**
     * Утилитарный класс: только статические методы.
     */
    private ChatQueue()
    {
    }

    /**
     * Добавляет сообщение в очередь игрока или отправляет его сразу.
     *
     * @param player    серверный игрок-получатель
     * @param message   готовый текст сообщения (с §-кодами цветов)
     * @param immediate true — отправить немедленно, минуя очередь;
     *                  false — поставить в очередь
     */
    public static void enqueue(ServerPlayer player, String message, boolean immediate)
    {
        if (player == null || message == null)
        {
            return;
        }

        // Немедленная отправка — без очереди (например, важный заголовок).
        if (immediate)
        {
            player.sendSystemMessage(Component.literal(message));
            return;
        }

        UUID uuid = player.getUUID();
        Deque<String> queue = QUEUES.computeIfAbsent(uuid, key -> new ArrayDeque<>());
        queue.addLast(message);

        // Защита от переполнения: если сообщений больше 6, оставляем первые 5
        // и самое последнее (свежее). Так старые промежуточные не копятся вечно.
        if (queue.size() > MAX_QUEUE_SIZE)
        {
            List<String> all = new ArrayList<>(queue);
            String last = all.get(all.size() - 1);

            Deque<String> trimmed = new ArrayDeque<>();
            for (int i = 0; i < MAX_QUEUE_SIZE - 1; i++)
            {
                trimmed.addLast(all.get(i));
            }
            trimmed.addLast(last);

            queue.clear();
            queue.addAll(trimmed);
        }
    }

    /**
     * Обёртка для немедленной отправки сообщения в чат.
     *
     * @param player  серверный игрок
     * @param message готовый текст
     */
    public static void enqueueImmediate(ServerPlayer player, String message)
    {
        enqueue(player, message, true);
    }

    /**
     * Тик очереди: для каждого игрока этого мира отправляет из очереди
     * одно сообщение, если прошло не меньше 30 тиков с предыдущего.
     * Вызывается каждый тик из CompanionTickHandler.
     *
     * @param level серверный мир
     */
    public static void tick(ServerLevel level)
    {
        if (level == null)
        {
            return;
        }

        long now = level.getGameTime();

        for (ServerPlayer player : level.players())
        {
            UUID uuid = player.getUUID();
            Deque<String> queue = QUEUES.get(uuid);

            // Нет очереди или она пуста — этому игроку отправлять нечего.
            if (queue == null || queue.isEmpty())
            {
                continue;
            }

            // Если время ещё не пришло — ждём следующего тика/секунды.
            Long next = NEXT_SEND_TIME.get(uuid);
            long nextTime = (next == null) ? 0L : next;
            if (now < nextTime)
            {
                continue;
            }

            // Берём самое старое сообщение и отправляем его в главном потоке.
            String message = queue.pollFirst();
            if (message != null)
            {
                player.sendSystemMessage(Component.literal(message));
                NEXT_SEND_TIME.put(uuid, now + MESSAGE_INTERVAL_TICKS);
            }
        }
    }

    /**
     * Показывает сообщение в action bar (строка над хотбаром) — не в чат.
     * Удобно для мелких и частых уведомлений (подсказки, обрывки разговоров).
     *
     * @param player  серверный игрок
     * @param message готовый текст
     */
    public static void actionBar(ServerPlayer player, String message)
    {
        if (player == null || message == null)
        {
            return;
        }
        // Второй аргумент true — вывести именно в action bar, а не в чат.
        player.displayClientMessage(Component.literal(message), true);
    }

    /**
     * Очищает очередь игрока (например, при выходе из мира).
     *
     * @param player серверный игрок
     */
    public static void clear(ServerPlayer player)
    {
        if (player == null)
        {
            return;
        }

        UUID uuid = player.getUUID();
        QUEUES.remove(uuid);
        NEXT_SEND_TIME.remove(uuid);
    }
}
