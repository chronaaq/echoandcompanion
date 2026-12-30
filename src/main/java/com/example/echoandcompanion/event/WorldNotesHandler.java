package com.example.echoandcompanion.event;

import com.example.echoandcompanion.config.EchoConfig;
import com.example.echoandcompanion.core.ChatQueue;
import com.example.echoandcompanion.core.NotesState;
import com.example.echoandcompanion.core.Quest;
import com.example.echoandcompanion.core.QuestManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.List;

/**
 * Записки в мире (этап 8).
 *
 * Раз в NOTE_INTERVAL_DAYS игровых дней (по умолчанию каждый день) с шансом
 * NOTE_CHANCE (по умолчанию 25%) рядом со случайным игроком на поверхности
 * появляется невидимая стойка для брони (ArmorStand) с текстом-запиской.
 * Текст выбирается из 15 записок — по 5 на каждую стадию прогресса квестов
 * (ранние Q0–Q3 / средние Q4–Q5 / поздние Q6–Q7).
 *
 * Чтобы записку было легко заметить, она:
 *  - подсвечена контуром (setGlowingTag(true));
 *  - испускает частицы ENCHANT / PORTAL / SOUL_FIRE_FLAME при спавне и
 *    каждые 10 тиков в течение нескольких секунд;
 *  - издаёт звук аметистового звона и зачарования при появлении;
 *  - игрок рядом (в радиусе 24 блоков) получает подсказку в чат.
 *
 * Последний день попытки хранится в SavedData мира ({@link NotesState}),
 * поэтому переживает перезапуск сервера и не даёт спавнить записки каждый тик.
 *
 * Экземпляр регистрируется на шине игровых событий в EchoAndCompanion:
 *     MinecraftForge.EVENT_BUS.register(new WorldNotesHandler());
 */
public class WorldNotesHandler
{
    /** Сколько раз пробуем найти подходящее место для записки. */
    private static final int PLACE_ATTEMPTS = 48;

    /** Минимальная дистанция от игрока при автоматическом спавне. */
    private static final double AUTO_MIN_DISTANCE = 3.0D;

    /** Радиус, в котором игрок получает подсказку «Где-то рядом...». */
    private static final double NOTE_MESSAGE_RADIUS = 24.0D;

    /** Минимальная дистанция от игрока для команды /echo note. */
    private static final double MANUAL_MIN_DISTANCE = 6.0D;

    /** Максимальная дистанция от игрока для команды /echo note. */
    private static final double MANUAL_MAX_DISTANCE = 10.0D;

    /** Сколько тиков (с шагом 10) вокруг записки летают частицы. */
    private static final int AMBIENT_PARTICLE_DURATION = 60;

    /** Ранние записки (квесты Q0–Q3 или все квесты ещё впереди). */
    private static final String[] EARLY_NOTES = {
            "§7Ты уже был здесь. Я помню этот запах.",
            "§7Если ты читаешь это — значит, снова начал.",
            "§7Он не враг. Он просто ждёт.",
            "§7В прошлый раз всё кончилось иначе.",
            "§7Не доверяй тишине."
    };

    /** Средние записки (квесты Q4–Q5). */
    private static final String[] MIDDLE_NOTES = {
            "§7Ты снова убиваешь. Как и тогда.",
            "§7Ты снова добр. Как и тогда.",
            "§7Он помнит твои шаги. Не лица.",
            "§7Слухи — это не слухи. Это запись.",
            "§7Я пытался сломать цикл. Не вышло."
    };

    /** Поздние записки (квесты Q6–Q7 или все квесты пройдены). */
    private static final String[] LATE_NOTES = {
            "§7Он не помнит, кем был. Ты — помнишь?",
            "§7Если отпустишь — мир запишет пустоту.",
            "§7Если оставишь — мир запишет тебя.",
            "§7За краем — тишина. Не ходи туда.",
            "§7Ты — не первый. Ты — не последний. Ты — сейчас."
    };

    /**
     * Событие тика уровня. Проверяем раз в секунду (каждые 20 тиков)
     * и только на сервере.
     *
     * @param event событие тика уровня
     */
    @SubscribeEvent
    public void onLevelTick(TickEvent.LevelTickEvent event)
    {
        if (event.phase != TickEvent.Phase.END)
        {
            return;
        }

        if (!(event.level instanceof ServerLevel level))
        {
            return;
        }

        // Проверяем не каждый тик, а раз в секунду — так дешевле и надёжнее.
        if (level.getGameTime() % 20L != 0L)
        {
            return;
        }

        // Список игроков именно этого измерения (не getNearestPlayer(0,0,0)).
        List<ServerPlayer> players = level.players();
        if (players.isEmpty())
        {
            return;
        }

        long day = level.getDayTime() / 24000L;
        NotesState state = NotesState.get(level);

        // В этот день уже пытались (удачно или нет) — выходим.
        if (day == state.getLastNoteDay())
        {
            return;
        }

        long interval = Math.max(1, EchoConfig.NOTE_INTERVAL_DAYS.get());
        long lastDay = state.getLastNoteDay();

        // Ещё не прошло нужное число игровых дней с прошлой попытки.
        if (lastDay >= 0L && day - lastDay < interval)
        {
            return;
        }

        // День попытки фиксируем сразу, даже если шанс не сработает:
        // иначе при неудаче проверка повторялась бы каждый тик до конца дня.
        state.setLastNoteDay(day);

        int chance = EchoConfig.NOTE_CHANCE.get();

        // Шанс: nextInt(100) даёт 0..99; если выпало >= chance — записки не будет.
        if (chance <= 0 || level.random.nextInt(100) >= chance)
        {
            return;
        }

        // Выбираем случайного игрока в этом измерении.
        ServerPlayer player = players.get(level.random.nextInt(players.size()));

        double maxRadius = Math.max(AUTO_MIN_DISTANCE + 1.0D, EchoConfig.NOTE_RADIUS.get());
        BlockPos notePos = findSurfacePosition(level, player, AUTO_MIN_DISTANCE, maxRadius);
        if (notePos == null)
        {
            return;
        }

        spawnNoteAt(level, player, notePos);

        // Подсказка в чат — только если записка появилась рядом с этим игроком.
        double centerX = notePos.getX() + 0.5D;
        double centerZ = notePos.getZ() + 0.5D;
        double distanceSqr = player.distanceToSqr(centerX, notePos.getY(), centerZ);

        if (distanceSqr <= NOTE_MESSAGE_RADIUS * NOTE_MESSAGE_RADIUS)
        {
            // Подсказка о записке — в action bar, чтобы не засорять чат.
            ChatQueue.actionBar(player, "§7Где-то рядом... будто кто-то оставил записку.");
        }
    }

    /**
     * Принудительно спавнит одну записку рядом с игроком (в радиусе 6–10 блоков).
     * Используется командой /echo note. Логика та же, что и при автоматическом спавне:
     * невидимая подсвеченная ArmorStand с текстом, частицы, звук и сообщение игроку.
     *
     * @param level  серверный мир
     * @param player игрок, рядом с которым нужна записка
     * @return позиция записки или null, если подходящего места не нашли
     */
    public static BlockPos spawnNoteNear(ServerLevel level, Player player)
    {
        if (level == null || player == null)
        {
            return null;
        }

        BlockPos notePos = findSurfacePosition(
                level, player, MANUAL_MIN_DISTANCE, MANUAL_MAX_DISTANCE);
        if (notePos == null)
        {
            return null;
        }

        spawnNoteAt(level, player, notePos);
        if (player instanceof ServerPlayer serverPlayer)
        {
            // Ответ на команду /echo note — в action bar, чтобы не засорять чат.
            ChatQueue.actionBar(serverPlayer, "§7Записка появилась рядом.");
        }
        else
        {
            player.sendSystemMessage(Component.literal("§7Записка появилась рядом."));
        }
        return notePos;
    }

    /**
     * Создаёт саму записку в указанной точке: невидимую ArmorStand с текстом,
     * подсветкой, частицами и звуком. Текст выбирается по прогрессу квестов.
     *
     * @param level   серверный мир
     * @param player  игрок (для выбора стадии квестов)
     * @param notePos позиция на поверхности (воздух над твёрдым блоком)
     */
    private static void spawnNoteAt(ServerLevel level, Player player, BlockPos notePos)
    {
        // Выбираем текст записки по прогрессу квестов игрока.
        String[] pool = switch (getQuestStage(player))
        {
            case 0 -> EARLY_NOTES;
            case 1 -> MIDDLE_NOTES;
            default -> LATE_NOTES;
        };
        String text = pool[level.random.nextInt(pool.length)];

        double x = notePos.getX() + 0.5D;
        double y = notePos.getY();
        double z = notePos.getZ() + 0.5D;

        // Невидимая стойка с текстом записки. Видимой её делают имя, свечение и частицы.
        ArmorStand stand = new ArmorStand(level, x, y, z);
        stand.setInvisible(true);
        stand.setNoGravity(true);
        stand.setInvulnerable(true);
        stand.setSilent(true);
        stand.setCustomNameVisible(true);
        stand.setCustomName(Component.literal(text));
        // Светящийся контур, чтобы записку было видно даже сквозь траву/листву.
        stand.setGlowingTag(true);
        level.addFreshEntity(stand);

        // Сразу при спавне: частицы и звук в радиусе слышимости игрока.
        spawnNoteParticles(level, x, y, z);
        playNoteSound(level, x, y, z);

        // Повторяем частицы каждые 10 тиков в течение AMBIENT_PARTICLE_DURATION тиков,
        // пока записка существует.
        MinecraftServer server = level.getServer();
        int baseTick = server.getTickCount();

        for (int offset = 10; offset <= AMBIENT_PARTICLE_DURATION; offset += 10)
        {
            final int step = offset;
            server.tell(new TickTask(baseTick + step, () ->
            {
                if (!stand.isAlive() || stand.isRemoved())
                {
                    return;
                }

                spawnNoteParticles(level, x, y, z);

                // Ещё один тихий звон на середине «подсветки».
                if (step == 30)
                {
                    level.playSound(null, x, y + 1.0D, z,
                            SoundEvents.AMETHYST_BLOCK_CHIME,
                            SoundSource.AMBIENT, 0.5F, 1.3F);
                }
            }));
        }
    }

    /**
     * Частицы вокруг записки: ENCHANT, PORTAL и SOUL_FIRE_FLAME.
     *
     * @param level серверный мир
     * @param x     центр записки X
     * @param y     уровень ног записки
     * @param z     центр записки Z
     */
    private static void spawnNoteParticles(ServerLevel level, double x, double y, double z)
    {
        level.sendParticles(ParticleTypes.ENCHANT, x, y + 1.2D, z, 28, 0.9D, 0.9D, 0.9D, 0.6D);
        level.sendParticles(ParticleTypes.PORTAL, x, y + 1.0D, z, 22, 0.8D, 0.8D, 0.8D, 0.05D);
        level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, x, y + 0.5D, z, 14, 0.5D, 0.4D, 0.5D, 0.01D);
    }

    /**
     * Звук появления записки: аметистовый звон и звук стола зачарований.
     *
     * @param level серверный мир
     * @param x     центр записки X
     * @param y     уровень ног записки
     * @param z     центр записки Z
     */
    private static void playNoteSound(ServerLevel level, double x, double y, double z)
    {
        // В 1.20.1 константа называется AMETHYST_BLOCK_CHIME (без BLOCK_ в начале).
        level.playSound(null, x, y + 1.0D, z,
                SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.AMBIENT, 0.8F, 1.1F);
        level.playSound(null, x, y + 1.0D, z,
                SoundEvents.ENCHANTMENT_TABLE_USE, SoundSource.AMBIENT, 0.6F, 1.0F);
    }

    /**
     * Ищет место на поверхности в заданном радиусе от игрока:
     * в точке записки — воздух, над ней — тоже воздух, под ней — твёрдый блок.
     * Так записка никогда не окажется внутри блока.
     *
     * @param level     серверный мир
     * @param player    игрок, вокруг которого ищем
     * @param minRadius минимальная дистанция
     * @param maxRadius максимальная дистанция
     * @return позиция для записки или null, если место не найдено
     */
    private static BlockPos findSurfacePosition(ServerLevel level, Player player,
                                                double minRadius, double maxRadius)
    {
        BlockPos base = player.blockPosition();

        for (int attempt = 0; attempt < PLACE_ATTEMPTS; attempt++)
        {
            double angle = level.random.nextDouble() * Math.PI * 2.0D;
            double distance = minRadius + level.random.nextDouble() * Math.max(0.0D, maxRadius - minRadius);

            int x = base.getX() + (int) Math.round(Math.cos(angle) * distance);
            int z = base.getZ() + (int) Math.round(Math.sin(angle) * distance);

            // Heightmap находит первый блок поверхности (без листвы) в колонке x,z.
            BlockPos surface = level.getHeightmapPos(
                    Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    new BlockPos(x, base.getY(), z)
            );

            if (!level.isInWorldBounds(surface))
            {
                continue;
            }

            BlockState at = level.getBlockState(surface);
            BlockState above = level.getBlockState(surface.above());
            BlockState below = level.getBlockState(surface.below());

            // В точке записки и над ней — воздух, под ней — твёрдый блок.
            if (at.isAir() && above.isAir() && below.isSolid())
            {
                return surface.immutable();
            }
        }

        return null;
    }

    /**
     * Определяет стадию прогресса квестов игрока для выбора текста записки:
     *  0 — ранние (Q0–Q3), 1 — средние (Q4–Q5), 2 — поздние (Q6–Q7 или всё пройдено).
     *
     * @param player игрок
     * @return номер стадии (0, 1 или 2)
     */
    private static int getQuestStage(Player player)
    {
        Quest current = QuestManager.getCurrentQuest(player);

        if (current == null || current.ordinal() >= Quest.Q6_FINAL_DIALOGUE.ordinal())
        {
            return 2;
        }
        if (current.ordinal() >= Quest.Q4_FIRST_FRAGMENT.ordinal())
        {
            return 1;
        }
        return 0;
    }
}
