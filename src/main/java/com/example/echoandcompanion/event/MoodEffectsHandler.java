package com.example.echoandcompanion.event;

import com.example.echoandcompanion.core.ChatQueue;
import com.example.echoandcompanion.entity.CompanionEntity;
import com.example.echoandcompanion.entity.CompanionMood;
import com.example.echoandcompanion.registry.ModEntities;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.List;

/**
 * Визуальные и звуковые эффекты состояния спутника:
 *  - имя над головой с настроением (обновляется раз в секунду);
 *  - до первого разговора — подсказка в имени «(ПКМ — поговорить)»;
 *  - первое приветствие, когда игрок впервые подходит к спутнику;
 *  - подсказка в action bar «[ПКМ] Поговорить со Спутником», если игрок смотрит на спутника;
 *  - частицы при смене настроения;
 *  - звуки при смене настроения, открытии фрагмента и возвращении.
 *
 * Экземпляр регистрируется на шине игровых событий в конструкторе {@code EchoAndCompanion}.
 * Статические методы звуков вызываются из CompanionEntity.
 */
public class MoodEffectsHandler
{
    /** Как часто обновлять имя над головой: 20 тиков = 1 секунда. */
    private static final int UPDATE_INTERVAL = 20;

    /** Ключ в persistent data спутника: ordinal настроения на прошлой проверке. */
    private static final String KEY_LAST_MOOD = "last_mood";

    /** Ключ в persistent data спутника: игрок уже хоть раз взаимодействовал со спутником. */
    private static final String KEY_HAS_BEEN_TALKED_TO = "has_been_talked_to";

    /** Ключ в persistent data спутника: первое приветствие уже отправлено. */
    private static final String KEY_FIRST_GREETING_SENT = "first_greeting_sent";

    /** Радиус, в котором спутник замечает игрока для первого приветствия. */
    private static final double FIRST_GREETING_RADIUS = 5.0D;

    /** Задержка перед первым приветствием: 20 тиков = 1 секунда. */
    private static final int FIRST_GREETING_DELAY_TICKS = 20;

    /** Радиус, в котором показывается подсказка «[ПКМ] Поговорить со Спутником». */
    private static final double HINT_RADIUS = 8.0D;

    /** Максимальный угол между взглядом игрока и направлением на спутника (в градусах). */
    private static final double HINT_MAX_ANGLE_DEGREES = 25.0D;

    /** Косинус максимального угла: если скалярное произведение больше — игрок смотрит на спутника. */
    private static final double HINT_MIN_DOT = Math.cos(Math.toRadians(HINT_MAX_ANGLE_DEGREES));

    /**
     * Тик уровня: раз в 20 тиков обновляем имя и частицы у всех спутников мира.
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

        // Только серверный мир: там есть сущности и данные мода.
        if (!(event.level instanceof ServerLevel level))
        {
            return;
        }

        // Раз в 20 тиков (1 секунда).
        if (level.getGameTime() % UPDATE_INTERVAL != 0)
        {
            return;
        }

        // Все спутники, загруженные в этом измерении.
        List<? extends CompanionEntity> companions =
                level.getEntities(ModEntities.COMPANION.get(), e -> true);

        for (CompanionEntity companion : companions)
        {
            updateDisplayName(companion);
            updateMoodParticles(companion, level);
            updateFirstGreeting(level, companion);
            updateInteractHint(level, companion);
        }
    }

    /**
     * Первое приветствие: когда игрок впервые подходит к спутнику ближе 5 блоков,
     * спутник один раз (флаг first_greeting_sent) пишет ему в чат через 20 тиков.
     *
     * @param level     серверный мир
     * @param companion спутник
     */
    private static void updateFirstGreeting(ServerLevel level, CompanionEntity companion)
    {
        CompoundTag data = companion.getPersistentData();

        // Приветствие уже отправляли — больше не нужно.
        if (data.getBoolean(KEY_FIRST_GREETING_SENT))
        {
            return;
        }

        // Ближайший игрок в радиусе 5 блоков.
        Player nearest = level.getNearestPlayer(companion, FIRST_GREETING_RADIUS);
        if (!(nearest instanceof ServerPlayer player))
        {
            return;
        }

        // Ставим флаг сразу, чтобы не запланировать приветствие дважды.
        data.putBoolean(KEY_FIRST_GREETING_SENT, true);

        // Ответ отправляем через 20 тиков, в главном потоке сервера.
        MinecraftServer server = level.getServer();
        server.tell(new TickTask(server.getTickCount() + FIRST_GREETING_DELAY_TICKS, () ->
                ChatQueue.enqueue(player,
                        "<Спутник> Эй... Ты меня слышишь? Нажми по мне ПКМ.", false)));
    }

    /**
     * Подсказка в action bar: если игрок ещё ни разу не взаимодействовал со спутником,
     * находится в радиусе 8 блоков и смотрит в его сторону (угол меньше 25°),
     * показываем «§e[ПКМ] Поговорить со Спутником».
     *
     * @param level     серверный мир
     * @param companion спутник
     */
    private static void updateInteractHint(ServerLevel level, CompanionEntity companion)
    {
        // Игрок уже общался со спутником — подсказка не нужна.
        if (companion.getPersistentData().getBoolean(KEY_HAS_BEEN_TALKED_TO))
        {
            return;
        }

        Player nearest = level.getNearestPlayer(companion, HINT_RADIUS);
        if (nearest == null)
        {
            return;
        }

        // Направление взгляда игрока (уже единичный вектор).
        Vec3 look = nearest.getLookAngle();

        // Вектор от глаз игрока к центру спутника.
        Vec3 toCompanion = companion.position()
                .add(0.0D, companion.getBbHeight() * 0.5D, 0.0D)
                .subtract(nearest.getEyePosition());

        double lengthSqr = toCompanion.lengthSqr();
        if (lengthSqr < 1.0E-6D)
        {
            return;
        }

        // Скалярное произведение единичных векторов = косинус угла между ними.
        double dot = look.dot(toCompanion.normalize());

        // Если угол меньше 25 градусов — игрок смотрит в сторону спутника.
        if (dot >= HINT_MIN_DOT && nearest instanceof ServerPlayer serverPlayer)
        {
            ChatQueue.actionBar(serverPlayer, "§e[ПКМ] Поговорить со Спутником");
        }
    }

    /**
     * Ставит спутнику имя над головой.
     * До первого взаимодействия — подсказка «§aСпутник §e(ПКМ — поговорить)»,
     * после — имя в зависимости от настроения и доверия.
     *
     * @param companion спутник
     */
    private static void updateDisplayName(CompanionEntity companion)
    {
        // Игрок ещё ни разу не общался со спутником — показываем подсказку, как начать.
        if (!companion.getPersistentData().getBoolean(KEY_HAS_BEEN_TALKED_TO))
        {
            companion.setCustomName(Component.literal("§aСпутник §e(ПКМ — поговорить)"));
            companion.setCustomNameVisible(true);
            return;
        }

        CompanionMood mood = companion.getMood();
        int trust = companion.getTrust();
        String name;

        // Для «ярких» настроений имя однозначное; для CALM смотрим на доверие.
        switch (mood)
        {
            case OFFENDED -> name = "§cСпутник (обижен)";
            case ANXIOUS -> name = "§eСпутник (тревожится)";
            case WITHDRAWN -> name = "§7Спутник (ушёл)";
            case HAPPY -> name = "§aСпутник §7(друг)";
            case CALM ->
            {
                if (trust >= 70)
                {
                    name = "§aСпутник §7(друг)";
                }
                else if (trust >= 40)
                {
                    name = "§aСпутник";
                }
                else if (trust >= 20)
                {
                    name = "§eСпутник (тревожится)";
                }
                else
                {
                    name = "§cСпутник (обижен)";
                }
            }
            default -> name = "§aСпутник";
        }

        companion.setCustomName(Component.literal(name));
        companion.setCustomNameVisible(true);
    }

    /**
     * Если настроение спутника изменилось с прошлой проверки — запоминает новое
     * и выпускает облачко частиц над головой.
     *
     * @param companion спутник
     * @param level     серверный мир
     */
    private static void updateMoodParticles(CompanionEntity companion, ServerLevel level)
    {
        int moodOrdinal = companion.getMood().ordinal();
        int lastMood = companion.getPersistentData().getInt(KEY_LAST_MOOD);

        // Настроение не менялось — частицы не нужны.
        if (moodOrdinal == lastMood)
        {
            return;
        }

        // Запоминаем новое настроение (getInt по умолчанию даёт 0 = CALM,
        // поэтому при первом тике в состоянии CALM частиц не будет — это нормально).
        companion.getPersistentData().putInt(KEY_LAST_MOOD, moodOrdinal);

        // Подбираем частицу под настроение.
        ParticleOptions particle = switch (companion.getMood())
        {
            case OFFENDED -> ParticleTypes.ANGRY_VILLAGER;
            case ANXIOUS -> ParticleTypes.CLOUD;
            case HAPPY -> ParticleTypes.HEART;
            case WITHDRAWN -> ParticleTypes.SMOKE;
            case CALM -> ParticleTypes.HAPPY_VILLAGER;
        };

        // 8 частиц над головой спутника (y + 2).
        // sendParticles(тип, x, y, z, количество, разброс X, Y, Z, скорость).
        level.sendParticles(
                particle,
                companion.getX(),
                companion.getY() + 2.0D,
                companion.getZ(),
                8,
                0.4D,
                0.4D,
                0.4D,
                0.02D
        );
    }

    /**
     * Звук смены настроения спутника.
     *
     * @param companion спутник
     */
    public static void playMoodSound(CompanionEntity companion)
    {
        // Звук проигрывает только сервер (он рассылает его всем игрокам рядом).
        if (companion.level().isClientSide())
        {
            return;
        }

        switch (companion.getMood())
        {
            case OFFENDED -> playAt(companion, SoundEvents.VILLAGER_NO);
            // NOTE_BLOCK_PLING — Holder<SoundEvent>, поэтому берём его значение через value().
            case ANXIOUS, CALM -> playAt(companion, SoundEvents.NOTE_BLOCK_PLING.value());
            case HAPPY -> playAt(companion, SoundEvents.PLAYER_LEVELUP);
            case WITHDRAWN -> playAt(companion, SoundEvents.VILLAGER_DEATH);
        }
    }

    /**
     * Звук открытия фрагмента тайны.
     *
     * @param companion спутник
     */
    public static void playFragmentSound(CompanionEntity companion)
    {
        if (companion.level().isClientSide())
        {
            return;
        }
        playAt(companion, SoundEvents.PLAYER_LEVELUP);
    }

    /**
     * Звук возвращения спутника к игроку.
     *
     * @param companion спутник
     */
    public static void playReturnSound(CompanionEntity companion)
    {
        if (companion.level().isClientSide())
        {
            return;
        }
        playAt(companion, SoundEvents.VILLAGER_YES);
    }

    /**
     * Проигрывает звук в точке спутника (слышат все игроки рядом).
     *
     * @param companion спутник
     * @param sound     звук
     */
    private static void playAt(CompanionEntity companion, SoundEvent sound)
    {
        companion.level().playSound(
                null,
                companion.getX(),
                companion.getY(),
                companion.getZ(),
                sound,
                SoundSource.NEUTRAL,
                1.0F,
                1.0F
        );
    }
}
