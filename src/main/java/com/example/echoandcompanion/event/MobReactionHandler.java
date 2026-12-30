package com.example.echoandcompanion.event;

import com.example.echoandcompanion.rumor.MobRumorStorage;
import com.example.echoandcompanion.rumor.Rumor;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.Wolf;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.Objects;

/**
 * Реакция мобов на «опасного» игрока.
 *
 * Если у моба есть слухи о плохих поступках игрока, суммарная угроза которых
 * не меньше 1.0, моб начинает его бояться: животные пугаются и убегают,
 * а волки ещё и рычат.
 *
 * Угроза считается как сумма по слухам:
 *     вес события × (надёжность / 100.0)
 * Например, один слух [kill_animal] (вес 2) с надёжностью 80 даёт 1.6 — этого
 * уже достаточно для реакции.
 *
 * Проверка идёт раз в 40 тиков (2 секунды) для каждого моба.
 *
 * Экземпляр регистрируется на шине игровых событий в {@code EchoAndCompanion}.
 */
public class MobReactionHandler
{
    /** Радиус, в котором ищем ближайшего игрока. */
    private static final double REACTION_RADIUS = 12.0;

    /** Как часто проверять (в тиках): 40 тиков = 2 секунды. */
    private static final int CHECK_INTERVAL = 40;

    /**
     * Порог суммарной угрозы, после которого моб реагирует.
     * 1.0 — чтобы хватало даже одного слуха о убийстве животного.
     */
    private static final double THREAT_THRESHOLD = 1.0;

    /**
     * Событие тика живой сущности. Приходит каждый тик для каждого моба,
     * поэтому первым делом отсеиваем всё лишнее.
     *
     * @param event событие тика сущности
     */
    @SubscribeEvent
    public void onLivingTick(LivingEvent.LivingTickEvent event)
    {
        // Нас интересуют только мобы (Mob) — у обычных сущностей нет памяти о слухах.
        if (!(event.getEntity() instanceof Mob mob))
        {
            return;
        }

        // Только серверный уровень.
        if (!(mob.level() instanceof ServerLevel level))
        {
            return;
        }

        // Раз в 40 тиков.
        if (level.getGameTime() % CHECK_INTERVAL != 0)
        {
            return;
        }

        // Ближайший игрок в радиусе 12 блоков. Если рядом никого нет — мобу некого бояться.
        Player nearest = level.getNearestPlayer(mob, REACTION_RADIUS);
        if (nearest == null)
        {
            return;
        }

        long now = level.getGameTime();

        // Суммарная угроза от слухов об ЭТОМ игроке.
        // ВАЖНО: double, а не int — иначе дробная часть (например, 1.6) терялась бы.
        double threat = 0.0;

        for (Rumor rumor : MobRumorStorage.getRumors(mob))
        {
            // Слухи о других игроках нас сейчас не интересуют.
            if (!Objects.equals(rumor.getPlayerId(), nearest.getUUID()))
            {
                continue;
            }

            // Опровергнутые и подавленные слухи не учитываем.
            if (rumor.isDenied() || rumor.isSuppressed(now))
            {
                continue;
            }

            // Вклад слуха: вес события × надёжность / 100.
            threat += rumor.getEvent().getWeight() * (rumor.getReliability() / 100.0);
        }

        if (threat >= THREAT_THRESHOLD)
        {
            // Животные пугаются игрока и убегают.
            if (mob instanceof Animal animal)
            {
                // Записываем игрока обидчиком: цель PanicGoal проверяет getLastHurtByMob().
                animal.setLastHurtByMob(nearest);
                animal.setLastHurtByPlayer(nearest);

                // Дополнительно разворачиваем животное в сторону от игрока и запускаем
                // движение, чтобы оно точно побежало, даже если паника ещё не успела сработать.
                // Направление: от игрока через животное дальше (animal + (animal - nearest)).
                if (animal.getNavigation().isDone())
                {
                    animal.getNavigation().moveTo(
                            animal.getX() + (animal.getX() - nearest.getX()),
                            animal.getY(),
                            animal.getZ() + (animal.getZ() - nearest.getZ()),
                            1.25D
                    );
                }
            }

            // Волки (они тоже Animal) дополнительно рычат.
            if (mob instanceof Wolf wolf)
            {
                // playSound слышен nearby игрокам; SoundEvents.WOLF_GROWL — рычание волка.
                wolf.playSound(SoundEvents.WOLF_GROWL, 1.0F, 1.0F);
            }
        }
    }
}
