package com.example.echoandcompanion.event;

import com.example.echoandcompanion.core.ChatQueue;
import com.example.echoandcompanion.core.EchoTrailManager;
import com.example.echoandcompanion.rumor.MobRumorStorage;
import com.example.echoandcompanion.rumor.RumorManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Обработчик тика мира для «слуховой» логики мода.
 *
 * Раз в 20 тиков (1 секунду) делает три вещи:
 *  1. запускает старение эхо-следов в мире (EchoTrailManager.tick);
 *  2. обновляет слухи у мобов рядом с игроками (MobRumorStorage.tick в радиусе 64);
 *  3. запускает распространение слухов между мобами (RumorManager.tick).
 *
 * Экземпляр регистрируется на шине игровых событий в конструкторе {@code EchoAndCompanion}:
 *
 *     MinecraftForge.EVENT_BUS.register(new CompanionTickHandler());
 */
public class CompanionTickHandler
{
    /** Как часто выполнять логику: 20 тиков = 1 секунда (при 20 тиках в секунду). */
    private static final int TICK_INTERVAL = 20;

    /** Радиус вокруг игрока, в котором обновляем слухи мобов. */
    private static final double MOB_RADIUS = 64.0;

    /**
     * Последний игровой тик, на котором уже старили эхо-следы.
     * Хранилище следов одно на весь мир (Overworld), а событие тика приходит
     * для каждого загруженного измерения, поэтому защищаемся от повторного
     * старения в одном и том же тике.
     */
    private static long lastTrailTickGameTime = Long.MIN_VALUE;

    /**
     * Событие тика уровня. Оно приходит и на клиенте, и на сервере,
     * причём дважды за тик (START и END), поэтому отсеиваем всё лишнее.
     *
     * @param event событие тика уровня
     */
    @SubscribeEvent
    public void onLevelTick(TickEvent.LevelTickEvent event)
    {
        // Только конец тика.
        if (event.phase != TickEvent.Phase.END)
        {
            return;
        }

        // Только серверный уровень: данные о следах и слухах живут на сервере.
        if (!(event.level instanceof ServerLevel level))
        {
            return;
        }

        // 0. Очередь сообщений в чат: обрабатываем каждый тик, чтобы сообщения
        // уходили с точным интервалом (не чаще одного раз в 30 тиков на игрока).
        ChatQueue.tick(level);

        // Раз в 20 тиков. gameTime — игровое время мира в тиках, оно увеличивается
        // на 1 каждый тик, поэтому остаток от деления на 20 равен нулю ровно раз в секунду.
        // В отличие от счётчика-поля это не сбивается при вызовах для разных измерений.
        long gameTime = level.getGameTime();
        if (gameTime % TICK_INTERVAL != 0)
        {
            return;
        }

        // 1. Старение эхо-следов.
        // Хранилище следов одно на весь мир, поэтому тикаем его не чаще одного раза
        // на один и тот же игровой тик (иначе в Незере и Энде следы старели бы повторно).
        if (gameTime != lastTrailTickGameTime)
        {
            lastTrailTickGameTime = gameTime;
            EchoTrailManager.get(level).tick(gameTime);
        }

        // 2. Старение слухов у мобов рядом с игроками этого измерения (радиус 64).
        // Set убирает дубли: если два игрока стоят рядом, один и тот же моб
        // не должен стареть дважды за один шаг.
        Set<Mob> nearbyMobs = new LinkedHashSet<>();
        for (ServerPlayer player : level.players())
        {
            List<Mob> mobs = level.getEntitiesOfClass(
                    Mob.class,
                    player.getBoundingBox().inflate(MOB_RADIUS)
            );
            nearbyMobs.addAll(mobs);
        }
        for (Mob mob : nearbyMobs)
        {
            MobRumorStorage.tick(mob);
        }

        // 3. Распространение слухов между мобами (раз в 20 тиков).
        RumorManager.tick(level);
    }
}
