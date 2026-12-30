package com.example.echoandcompanion.event;

import com.example.echoandcompanion.core.ChatQueue;
import com.example.echoandcompanion.core.PlayerEchoKnowledge;
import com.example.echoandcompanion.core.QuestManager;
import com.example.echoandcompanion.entity.CompanionDialogue;
import com.example.echoandcompanion.rumor.MobRumorStorage;
import com.example.echoandcompanion.rumor.Rumor;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Подслушивание: если рядом с игроком стоят хотя бы два моба,
 * которые знают слухи, игрок может случайно услышать обрывок разговора.
 *
 * Проверка идёт раз в 40 тиков (2 секунды) с шансом 30%.
 *
 * Экземпляр регистрируется на шине игровых событий в {@code EchoAndCompanion}.
 */
public class EavesdropHandler
{
    /** Радиус, в котором ищем мобов-«болтунов». */
    private static final double RADIUS = 8.0;

    /** Как часто проверять (в тиках): 40 тиков = 2 секунды. */
    private static final int CHECK_INTERVAL = 40;

    /** Шанс подслушать разговор за одну проверку, в процентах. */
    private static final int CHANCE_PERCENT = 30;

    /** Кулдаун показа обрывка в action bar: 3600 тиков = 3 минуты на игрока. */
    private static final long MESSAGE_COOLDOWN_TICKS = 3600L;

    /**
     * Игровое время последнего показа обрывка каждому игроку (UUID -> gameTime).
     * Сам обрывок при этом продолжает записываться в знания игрока и засчитываться
     * в квест каждый раз — ограничивается только показ текста, чтобы action bar
     * не перекрывался слишком часто.
     */
    private final Map<UUID, Long> lastMessageTimes = new HashMap<>();

    /**
     * Событие тика игрока. Приходит и на клиенте, и на сервере —
     * работаем только на сервере.
     *
     * @param event событие тика игрока
     */
    @SubscribeEvent
    public void onPlayerTick(TickEvent.PlayerTickEvent event)
    {
        // Только конец тика (событие приходит дважды за тик: START и END).
        if (event.phase != TickEvent.Phase.END)
        {
            return;
        }

        Player player = event.player;

        // Только серверный мир (на клиенте нет ни слухов, ни persistent data).
        if (!(player.level() instanceof ServerLevel level))
        {
            return;
        }

        // Раз в 40 тиков. gameTime растёт на 1 каждый тик, поэтому остаток от деления
        // на 40 равен нулю ровно раз в 2 секунды.
        if (level.getGameTime() % CHECK_INTERVAL != 0)
        {
            return;
        }

        // Шанс 30%: nextInt(100) даёт 0..99; 70 и больше — не подслушали.
        if (level.random.nextInt(100) >= CHANCE_PERCENT)
        {
            return;
        }

        // Все мобы в радиусе 8 блоков от игрока.
        List<Mob> nearbyMobs = level.getEntitiesOfClass(
                Mob.class,
                player.getBoundingBox().inflate(RADIUS)
        );

        // Оставляем только тех, у кого есть хотя бы один слух.
        List<Mob> talkingMobs = new ArrayList<>();
        for (Mob mob : nearbyMobs)
        {
            if (!MobRumorStorage.getRumors(mob).isEmpty())
            {
                talkingMobs.add(mob);
            }
        }

        // Нужно минимум двое «разговаривающих» — иначе подслушивать нечего.
        if (talkingMobs.size() < 2)
        {
            return;
        }

        // Случайный моб из толпы и случайный слух из его памяти.
        Mob speaker = talkingMobs.get(level.random.nextInt(talkingMobs.size()));
        List<Rumor> speakerRumors = MobRumorStorage.getRumors(speaker);
        Rumor rumor = speakerRumors.get(level.random.nextInt(speakerRumors.size()));

        // Обрывок разговора показываем в action bar (строка над хотбаром), а НЕ в чат:
        // серый курсив (§7 — серый, §o — курсив). describeEvent возвращает естественную
        // фразу: "убил животное", "срубил дерево"... Получается:
        // "...говорили, что ты убил животное..."
        // Чтобы action bar не спамился, показываем обрывок не чаще раза в 3 минуты
        // (3600 тиков) на игрока. Знания и квест обновляются при каждом подслушивании.
        if (player instanceof ServerPlayer serverPlayer)
        {
            long now = level.getGameTime();
            Long last = lastMessageTimes.get(serverPlayer.getUUID());
            if (last == null || now - last >= MESSAGE_COOLDOWN_TICKS)
            {
                lastMessageTimes.put(serverPlayer.getUUID(), now);
                ChatQueue.actionBar(serverPlayer,
                        "§7§o...говорили, что ты "
                                + CompanionDialogue.describeEvent(rumor.getEvent()) + "...");
            }
        }

        // Запоминаем подслушанное в знания игрока — только по-русски, без предлога "от",
        // чтобы не путаться с падежами источника:
        //   "убийство животного (Корова)"
        //   "убийство животного (Спутник)"
        String entry = CompanionDialogue.getEventName(rumor.getEvent())
                + " (" + CompanionDialogue.getSourceName(rumor.getSourceType()) + ")";
        PlayerEchoKnowledge.addEavesdropped(player, entry);

        // --- Квест Q3: подслушать разговор ---
        // Увеличивает счётчик q3_eavesdropped и, если это текущий квест, засчитывает его.
        QuestManager.markEavesdropped(player);
    }
}
