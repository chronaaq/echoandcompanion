package com.example.echoandcompanion.rumor;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Распространение слухов между мобами.
 *
 * Как работает: раз в 20 тиков (1 секунда) для каждого игрока собираются все мобы
 * в радиусе 64 блоков (включая спутника — он тоже Mob). Каждый моб, у которого есть
 * слухи, может «шепнуть» один случайный слух другому живому мобу в радиусе 8 блоков
 * (шанс 50% на каждую цель). Получатель запоминает копию слуха с пониженной надёжностью.
 * Так слух расползается по округе от моба к мобу.
 *
 * CompanionEntity — тоже Mob (наследник PathfinderMob), поэтому он участвует
 * в этом процессе на общих основаниях: и как источник (передаёт свои слухи),
 * и как цель (принимает чужие).
 *
 * Вызывается из {@code CompanionTickHandler} раз в 20 игровых тиков.
 */
public final class RumorManager
{
    /** Радиус вокруг игрока, в котором мобы участвуют в распространении слухов. */
    private static final double PLAYER_RADIUS = 64.0;

    /** Радиус, в котором моб-источник может «шепнуть» слух другому мобу. */
    private static final double SPREAD_RADIUS = 8.0;

    /** Шанс передачи слуха за одну попытку, в процентах. */
    private static final int SPREAD_CHANCE_PERCENT = 50;

    /**
     * Утилитарный класс: все методы статические.
     */
    private RumorManager()
    {
    }

    /**
     * Один шаг распространения слухов в указанном измерении.
     * Вызывается раз в 20 игровых тиков из CompanionTickHandler.
     *
     * @param level серверный уровень (измерение)
     */
    public static void tick(ServerLevel level)
    {
        // Текущее игровое время нужно для проверки подавления слухов.
        long now = level.getGameTime();

        // Перебираем всех игроков измерения: слухи живут только рядом с игроками,
        // далёкие мобы не нагружают сервер.
        for (ServerPlayer player : level.players())
        {
            // Все мобы (животные, жители, монстры, спутник) в радиусе 64 блоков от игрока.
            List<Mob> nearbyMobs = level.getEntitiesOfClass(
                    Mob.class,
                    player.getBoundingBox().inflate(PLAYER_RADIUS)
            );

            // LinkedHashSet убирает дубли: если два игрока стоят рядом, один и тот же моб
            // не должен обрабатываться дважды за один шаг (порядок обхода сохраняется).
            Set<Mob> sources = new LinkedHashSet<>(nearbyMobs);

            for (Mob source : sources)
            {
                // Слухи моба-источника. Если их нет — ему нечего рассказывать.
                List<Rumor> sourceRumors = MobRumorStorage.getRumors(source);
                if (sourceRumors.isEmpty())
                {
                    continue;
                }

                // Кого источник может «услышать»: другие живые мобы в радиусе 8 блоков.
                // m != source — не передаём слух самому себе.
                List<Mob> targets = level.getEntitiesOfClass(
                        Mob.class,
                        source.getBoundingBox().inflate(SPREAD_RADIUS),
                        m -> m != source && m.isAlive()
                );

                for (Mob target : targets)
                {
                    // Шанс 50%: nextInt(100) даёт 0..99; 50 и больше — передача не состоялась.
                    if (level.random.nextInt(100) >= SPREAD_CHANCE_PERCENT)
                    {
                        continue;
                    }

                    // Выбираем случайный слух из памяти источника.
                    Rumor chosen = sourceRumors.get(level.random.nextInt(sourceRumors.size()));

                    // Подавленный или опровергнутый слух не распространяется.
                    if (chosen.isSuppressed(now) || chosen.isDenied())
                    {
                        continue;
                    }

                    // Дедупликация: если получатель уже знает этот же слух
                    // (то же событие от того же игрока) — второй раз не добавляем.
                    if (hasRumor(target, chosen))
                    {
                        continue;
                    }

                    // Создаём копию для получателя: источник — target,
                    // надёжность снижена, directWitness = false.
                    Rumor copy = chosen.copyForTransfer(target.getUUID());
                    MobRumorStorage.addRumor(target, copy);
                }
            }
        }
    }

    /**
     * Проверяет, есть ли у моба уже слух с таким же событием и тем же игроком.
     *
     * @param mob    проверяемый моб
     * @param chosen слух, который хотим передать
     * @return true, если такой слух уже есть
     */
    private static boolean hasRumor(Mob mob, Rumor chosen)
    {
        for (Rumor existing : MobRumorStorage.getRumors(mob))
        {
            if (existing.getEvent() == chosen.getEvent()
                    && Objects.equals(existing.getPlayerId(), chosen.getPlayerId()))
            {
                return true;
            }
        }
        return false;
    }
}
