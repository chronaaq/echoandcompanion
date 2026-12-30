package com.example.echoandcompanion.event;

import com.example.echoandcompanion.config.EchoConfig;
import com.example.echoandcompanion.rumor.MobRumorStorage;
import com.example.echoandcompanion.rumor.Rumor;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.Iterator;
import java.util.List;

/**
 * Забывание старых слухов.
 *
 * Раз в игровой день (когда день доходит до 100-го тика) у мобов рядом с игроками
 * «старые» слухи теряют надёжность на 10. Слух, у которого надёжность упала до 0,
 * забывается совсем.
 *
 * Экземпляр регистрируется на шине игровых событий в {@code EchoAndCompanion}.
 */
public class RumorForgetHandler
{
    /** Тик внутри игрового дня, на котором запускается забывание. */
    private static final long FORGET_DAY_TIME = 100L;

    /** Радиус вокруг игрока, в котором обрабатываем мобов. */
    private static final double MOB_RADIUS = 64.0;

    /**
     * Событие тика уровня. Приходит каждый тик для каждого измерения,
     * но срабатываем мы только один раз в игровой день — на тике 100.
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

        // Только серверный уровень.
        if (!(event.level instanceof ServerLevel level))
        {
            return;
        }

        // dayTime — игровое время суток: 0 — рассвет, 24000 тиков = 1 игровой день.
        // Условие dayTime % 24000 == 100 выполняется ровно один тик в сутки,
        // поэтому проверять «раз в 20 тиков» отдельно не нужно — иначе при сдвиге
        // dayTime командой /time set можно было бы вообще пропустить этот момент.
        if (level.getDayTime() % 24000L != FORGET_DAY_TIME)
        {
            return;
        }

        // Возраст (в тиках), после которого слух начинает забываться:
        // rumorDecayDays игровых дней из конфига (по умолчанию 3 дня = 72000 тиков).
        long forgetAfterTicks = EchoConfig.RUMOR_DECAY_DAYS.get() * 24000L;

        // Максимальный возраст слуха: старше него слух удаляется полностью
        // (по умолчанию 240000 тиков = 10 игровых дней).
        long maxAgeTicks = EchoConfig.RUMOR_MAX_AGE.get();

        // Обрабатываем мобов рядом с каждым игроком этого измерения.
        for (ServerPlayer player : level.players())
        {
            List<Mob> mobs = level.getEntitiesOfClass(
                    Mob.class,
                    player.getBoundingBox().inflate(MOB_RADIUS)
            );

            for (Mob mob : mobs)
            {
                List<Rumor> rumors = MobRumorStorage.getRumors(mob);
                if (rumors.isEmpty())
                {
                    continue;
                }

                boolean changed = false;

                // Идём итератором, потому что удаляем элементы прямо в цикле.
                Iterator<Rumor> iterator = rumors.iterator();
                while (iterator.hasNext())
                {
                    Rumor rumor = iterator.next();

                    // Слух старше максимального возраста — забываем полностью.
                    if (rumor.getAge() > maxAgeTicks)
                    {
                        iterator.remove();
                        changed = true;
                        continue;
                    }

                    // Слух ещё не старый — не трогаем.
                    if (rumor.getAge() <= forgetAfterTicks)
                    {
                        continue;
                    }

                    // Старый слух теряет 10 надёжности (но не ниже 0).
                    rumor.decayReliability(10);
                    changed = true;

                    // Надёжность упала до нуля — слух забыт полностью.
                    if (rumor.getReliability() <= 0)
                    {
                        iterator.remove();
                    }
                }

                // Записываем обновлённый список обратно в память моба.
                // Если ничего не менялось — лишний раз NBT не перезаписываем.
                if (changed)
                {
                    MobRumorStorage.setRumors(mob, rumors);
                }
            }
        }
    }
}
