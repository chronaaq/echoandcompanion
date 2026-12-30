package com.example.echoandcompanion.event;

import com.example.echoandcompanion.config.EchoConfig;
import com.example.echoandcompanion.entity.CompanionEntity;
import com.example.echoandcompanion.entity.CompanionMood;
import com.example.echoandcompanion.registry.ModEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerSleepInBedEvent;
import net.minecraftforge.event.entity.player.PlayerWakeUpEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Сны игрока — сцены-видения с тёмной площадкой, силуэтом, частицами,
 * звуками и текстом, который дополнительно дублируется в чат.
 *
 * Как это работает:
 *  1. Когда игрок ложится в кровать рядом со спутником, в данных спутника
 *     запоминается база игрока (last_base).
 *  2. После пробуждения (PlayerWakeUpEvent) проверяется, что игрок сейчас
 *     не в активном сне и что с прошлого запуска прошло достаточно времени
 *     (gameTime > dream_just_started_until). Затем через 30 тиков (1.5 сек)
 *     планируется tryStartDream(sp, false). Перед самым запуском проверка
 *     повторяется ещё раз.
 *  3. tryStartDream проверяет кулдаун (last_dream_time + DREAM_MIN_NIGHTS * 12000)
 *     и шанс DREAM_CHANCE, выбирает категорию сна, а внутри категории —
 *     случайный текст, исключая прошлый last_dream.
 *  4. Сначала сессия кладётся в ACTIVE_DREAMS, ставятся флаги
 *     dream_in_progress = true и dream_just_started_until = gameTime + duration + 40.
 *     И только ПОТОМ строится площадка и игрок телепортируется в сцену.
 *  5. Через 10 тиков после телепорта игроку в чат приходят строки
 *     "§5§o=== Сон ===" и "§5§o" + текст сна; тот же текст висит над площадкой.
 *  6. Через duration = max(100, DREAM_DURATION_TICKS) тиков сцена нормально
 *     завершается: блоки восстанавливаются, сущности удаляются, игрок
 *     возвращается на returnPos, снимается dream_in_progress, сессия удаляется
 *     из ACTIVE_DREAMS, выдаётся SLOW_FALLING на 60 тиков и только здесь
 *     отправляется "§5§oТы просыпаешься. Сон всё ещё перед глазами...".
 *  7. abortDream используется только для аварийного завершения (выход, смерть,
 *     ручной сброс). Он не пишет "Ты просыпаешься..." и не запускает новый сон.
 *
 * Защита от зацикливания:
 *  - ACTIVE_DREAMS — единый источник правды об активных сценах;
 *  - triggerDream не запускает второй сон поверх активного;
 *  - PlayerTickEvent только сбрасывает «залипший» флаг, если сессии нет
 *    в ACTIVE_DREAMS, и никогда не вызывает abortDream;
 *  - dream_just_started_until не даёт пробуждению сразу запустить следующий сон.
 *
 * Экземпляр регистрируется на шине игровых событий в EchoAndCompanion:
 *     MinecraftForge.EVENT_BUS.register(new DreamSleepHandler());
 */
public class DreamSleepHandler
{
    /** Радиус, в котором спутник считается «рядом» с кроватью/игроком. */
    private static final double COMPANION_RADIUS = 32.0D;

    /** Половина размера площадки: 2 => площадка 5x5 (dx/dz от -2 до +2). */
    private static final int PLATFORM_RADIUS = 2;

    /** Сколько блоков воздуха над полом расчищать под игрока и текст (dy 0..3). */
    private static final int SCENE_FREE_AIR_HEIGHT = 4;

    /** Отступ от верхней границы мира: центр сцены не выше maxBuildHeight - 12. */
    private static final int SCENE_TOP_MARGIN = 12;

    /** Отступ от нижней границы мира. */
    private static final int SCENE_BOTTOM_MARGIN = 2;

    /** Высоты над игроком (6..12 блоков), где ищем свободное место для сцены. */
    private static final int[] SCENE_HEIGHT_OFFSETS = {8, 7, 9, 6, 10, 11, 12};

    /** Сколько последних снов хранить в dream_history. */
    private static final int MAX_HISTORY = 5;

    /** Задержка после пробуждения перед попыткой запуска сна (30 тиков = 1.5 сек). */
    private static final int WAKE_TRIGGER_DELAY_TICKS = 30;

    /** Через сколько тиков после телепорта показать текст сна в чат. */
    private static final int CHAT_TEXT_DELAY_TICKS = 10;

    /** Раз в сколько тиков проверять «залипший» флаг dream_in_progress. */
    private static final int STALE_FLAG_CHECK_INTERVAL = 20;

    /** Кулдаун считается в «ночах»: 1 ночь = 12000 тиков (половина суток). */
    private static final long TICKS_PER_NIGHT = 12000L;

    /** Минимальная длительность сцены сна в тиках. */
    private static final int MIN_DREAM_DURATION = 100;

    // Ключи persistent data игрока и спутника.
    private static final String KEY_DREAM_IN_PROGRESS = "dream_in_progress";
    private static final String KEY_DREAM_JUST_STARTED_UNTIL = "dream_just_started_until";
    private static final String KEY_LAST_DREAM_TIME = "last_dream_time";
    private static final String KEY_LAST_DREAM = "last_dream";
    private static final String KEY_LAST_DREAM_TITLE = "last_dream_title";
    private static final String KEY_DREAM_HISTORY = "dream_history";
    private static final String KEY_LAST_BASE = "last_base";

    /**
     * Активные сессии сна по UUID игрока — ЕДИНСТВЕННЫЙ источник правды.
     * ConcurrentHashMap выбран на случай обращения из разных потоков/задач.
     */
    private static final Map<UUID, DreamSession> ACTIVE_DREAMS = new ConcurrentHashMap<>();

    /**
     * Пустой конструктор. Forge создаёт экземпляр обработчика сам через
     * {@code new DreamSleepHandler()} в EchoAndCompanion.
     */
    public DreamSleepHandler()
    {
    }

    /**
     * Категории снов. Каждая хранит русское название (для книги и
     * last_dream_title) и список текстов (3/3/3/2 строки).
     */
    private enum DreamCategory
    {
        EARLY("Память", List.of(
                "Ты видишь себя со спины. Ты идёшь куда-то. Спутник идёт за тобой.",
                "Сон: пустой мир. Только ты и чей-то голос зовёт тебя по имени.",
                "Ты падаешь. Внизу — свет. Спутник протягивает руку."
        )),
        MIDDLE("Эхо", List.of(
                "Сон: ты стоишь на месте спутника. Он смотрит на тебя твоими глазами.",
                "Ты слышишь шёпот: «Ты был здесь раньше».",
                "Сон: старый дом. На стене — твой почерк. Ты не помнишь, как писал."
        )),
        LATE("Правда", List.of(
                "Сон: ты — эхо. Ты повторяешь чужие шаги. Кто-то идёт за тобой.",
                "Ты видишь себя. Ты видишь его. Вы одинаковые. Один из вас — запись.",
                "Сон: пустота. В ней — одна строка: «Ты не первый. Ты не последний.»"
        )),
        WARNING("Тревога", List.of(
                "Сон: тёмная комната. В углу кто-то плачет. Это не ты. Это тот, кем ты был.",
                "Сон: овца смотрит на тебя. У неё твоё лицо. Она помнит, что ты сделал."
        ));

        /** Русское название категории для книги и last_dream_title. */
        final String title;

        /** Тексты снов именно этой категории. */
        final List<String> texts;

        DreamCategory(String title, List<String> texts)
        {
            this.title = title;
            this.texts = texts;
        }
    }

    /**
     * Событие попытки лечь в кровать. Работает только на сервере
     * и только если рядом со спящим игроком есть спутник.
     * Здесь мы лишь запоминаем базу игрока в данных спутника (last_base).
     *
     * @param event событие сна в кровати
     */
    @SubscribeEvent
    public void onPlayerSleep(PlayerSleepInBedEvent event)
    {
        Player player = event.getEntity();

        // Нам нужен только серверный игрок в серверном мире.
        if (!(player instanceof ServerPlayer))
        {
            return;
        }
        if (!(player.level() instanceof ServerLevel level))
        {
            return;
        }

        List<CompanionEntity> companions = level.getEntitiesOfClass(
                CompanionEntity.class,
                player.getBoundingBox().inflate(COMPANION_RADIUS)
        );
        if (companions.isEmpty())
        {
            return;
        }

        // Запоминаем базу игрока в persistent data спутника
        // (одним long-числом, как BlockPos.asLong()).
        CompanionEntity companion = companions.get(0);
        companion.getPersistentData().putLong(KEY_LAST_BASE, player.blockPosition().asLong());
    }

    /**
     * Событие пробуждения игрока. Сон запускается только если:
     *  - игрок не находится в активном сне (dream_in_progress == false);
     *  - gameTime > dream_just_started_until (не сразу после прошлого сна/сцены).
     * Сам запуск планируется через 30 тиков, и перед ним проверка повторяется
     * ещё раз — это защищает от повторного запуска и зацикливания.
     *
     * @param event событие пробуждения
     */
    @SubscribeEvent
    public void onPlayerWakeUp(PlayerWakeUpEvent event)
    {
        // Нам нужен только серверный игрок (на клиенте сцену не запускаем).
        if (!(event.getEntity() instanceof ServerPlayer sp))
        {
            return;
        }
        if (sp.level().isClientSide())
        {
            return;
        }
        if (!(sp.level() instanceof ServerLevel level))
        {
            return;
        }

        CompoundTag data = sp.getPersistentData();

        // Игрок уже в активном сне — ничего не планируем.
        if (data.getBoolean(KEY_DREAM_IN_PROGRESS))
        {
            return;
        }

        // Защита от немедленного повтора после прошлого сна.
        long now = level.getGameTime();
        if (now <= data.getLong(KEY_DREAM_JUST_STARTED_UNTIL))
        {
            return;
        }

        MinecraftServer server = level.getServer();
        if (server == null)
        {
            return;
        }

        // Планируем запуск через 30 тиков (1.5 секунды).
        server.tell(new TickTask(server.getTickCount() + WAKE_TRIGGER_DELAY_TICKS, () ->
        {
            // Игрок мог умереть, выйти или снова лечь спать за эти 30 тиков.
            if (sp.isRemoved() || sp.isDeadOrDying() || sp.isSleeping())
            {
                return;
            }
            if (!(sp.level() instanceof ServerLevel currentLevel))
            {
                return;
            }

            CompoundTag currentData = sp.getPersistentData();

            // Повторная проверка: не идёт ли уже сон (по флагу или по карте).
            if (currentData.getBoolean(KEY_DREAM_IN_PROGRESS)
                    || ACTIVE_DREAMS.containsKey(sp.getUUID()))
            {
                return;
            }
            if (currentLevel.getGameTime() <= currentData.getLong(KEY_DREAM_JUST_STARTED_UNTIL))
            {
                return;
            }

            tryStartDream(sp, false);
        }));
    }

    /**
     * Публичная точка входа для команды /companion dream и внутренних вызовов.
     *
     * @param sp    серверный игрок
     * @param force true — принудительный запуск: игнорирует кулдаун, шанс и
     *              необходимость спутника рядом (но не отменяет проверки
     *              уровня и запрета второго сна поверх активного)
     * @return true, если сон успешно запущен (сессия создана)
     */
    public static boolean triggerDream(ServerPlayer sp, boolean force)
    {
        return tryStartDream(sp, force);
    }

    /**
     * @param sp серверный игрок
     * @return true, если у игрока сейчас есть активная сессия сна в ACTIVE_DREAMS
     */
    public static boolean isDreamActive(ServerPlayer sp)
    {
        return sp != null && ACTIVE_DREAMS.containsKey(sp.getUUID());
    }

    /**
     * @param sp серверный игрок
     * @return true, если у игрока стоит флаг dream_in_progress
     */
    public static boolean isDreamInProgress(ServerPlayer sp)
    {
        return sp != null && sp.getPersistentData().getBoolean(KEY_DREAM_IN_PROGRESS);
    }

    /**
     * Общая проверка условий и запуск сцены сна.
     *
     * Если сон уже идёт (есть сессия в ACTIVE_DREAMS или стоит флаг
     * dream_in_progress) — новый сон НЕ запускается, игроку пишется
     * "Сон уже идёт.", метод возвращает false.
     *
     * @param sp    серверный игрок
     * @param force true — принудительный запуск (без шанса, кулдауна, спутника рядом)
     * @return true, если сон успешно запущен
     */
    private static boolean tryStartDream(ServerPlayer sp, boolean force)
    {
        if (sp == null)
        {
            return false;
        }
        if (!(sp.level() instanceof ServerLevel level))
        {
            return false;
        }
        if (sp.isRemoved() || sp.isDeadOrDying())
        {
            return false;
        }

        CompoundTag data = sp.getPersistentData();

        // Запрет второго сна поверх активного: проверяем и карту, и флаг.
        if (ACTIVE_DREAMS.containsKey(sp.getUUID())
                || data.getBoolean(KEY_DREAM_IN_PROGRESS))
        {
            sp.sendSystemMessage(Component.literal("Сон уже идёт."));
            return false;
        }

        long now = level.getGameTime();

        // Для обычного (не принудительного) сна уважаем «паузу» после прошлого сна.
        if (!force && now <= data.getLong(KEY_DREAM_JUST_STARTED_UNTIL))
        {
            return false;
        }

        // Для обычного сна спутник должен быть рядом (32 блока).
        // Для принудительного запуска ищем ближайшего спутника в мире (если его
        // нет — сон всё равно запустится, категория будет выбрана по 0 фрагментов).
        CompanionEntity companion = findNearbyCompanion(level, sp);
        if (!force && companion == null)
        {
            return false;
        }
        if (companion == null)
        {
            companion = findAnyCompanion(level, sp);
        }

        if (!force)
        {
            // Кулдаун по игровому времени (gameTime в тиках), а не по номеру дня:
            // так он не ломается при /time set night и переходе через полночь.
            // 1 «ночь» = 12000 тиков.
            long lastTime = data.getLong(KEY_LAST_DREAM_TIME);
            long cooldownTicks = (long) EchoConfig.DREAM_MIN_NIGHTS.get() * TICKS_PER_NIGHT;
            if (lastTime > 0L && now - lastTime < cooldownTicks)
            {
                return false;
            }

            // Шанс сна: nextInt(100) даёт 0..99; если выпало >= DREAM_CHANCE — сна не будет.
            int chance = EchoConfig.DREAM_CHANCE.get();
            if (level.random.nextInt(100) >= chance)
            {
                return false;
            }
        }

        // Категория и текст: внутри категории исключаем прошлый last_dream.
        DreamCategory category = chooseCategory(level, companion);
        String dreamText = chooseDreamText(level, category, data);

        // Сразу записываем выбранный текст в last_dream: следующий сон
        // исключит его из кандидатов и текст не будет повторяться.
        data.putString(KEY_LAST_DREAM, dreamText);

        // Длительность сцены: не меньше 100 тиков.
        int duration = Math.max(MIN_DREAM_DURATION, EchoConfig.DREAM_DURATION_TICKS.get());

        // Ищем площадку на 6..12 блоков выше игрока (предпочтительно 8),
        // не выше maxBuildHeight - 12; чанк обязательно прогружается.
        BlockPos center = findSceneCenter(level, sp);

        // Создаём сессию с исходной позицией/поворотом (до телепортации!).
        DreamSession session = new DreamSession(
                sp,
                level,
                sp.blockPosition(),
                sp.getYRot(),
                sp.getXRot(),
                center,
                category,
                dreamText,
                now + duration
        );

        // ВАЖНО: СНАЧАЛА регистрируем сессию и ставим флаги...
        ACTIVE_DREAMS.put(sp.getUUID(), session);
        data.putBoolean(KEY_DREAM_IN_PROGRESS, true);
        data.putLong(KEY_DREAM_JUST_STARTED_UNTIL, now + duration + 40L);

        // ...и ТОЛЬКО ПОТОМ строим блоки и телепортируем игрока.
        try
        {
            startScene(sp, session, center, duration);
        }
        catch (RuntimeException e)
        {
            // Если постройка/телепортация упала с исключением — аккуратно
            // откатываем всё (без сообщения "Ты просыпаешься...").
            abortDream(sp);
            return false;
        }

        return true;
    }

    /**
     * Выбирает категорию сна:
     *  - trust < 20 или настроение OFFENDED/ANXIOUS -> 50% шанс WARNING;
     *  - иначе по фрагментам: 0 -> EARLY, 1–3 -> MIDDLE, 4 -> LATE.
     *
     * @param level     серверный мир (используется random для 50%-шанса)
     * @param companion спутник (может быть null при тестовом запуске без спутника)
     * @return категория сна
     */
    private static DreamCategory chooseCategory(ServerLevel level, CompanionEntity companion)
    {
        boolean disturbed = false;
        if (companion != null)
        {
            CompanionMood mood = companion.getMood();
            disturbed = companion.getTrust() < 20
                    || mood == CompanionMood.OFFENDED
                    || mood == CompanionMood.ANXIOUS;
        }

        // Тревожный сон — только в половине случаев, чтобы при плохом
        // состоянии спутника всё равно выпадали и обычные сны.
        if (disturbed && level.random.nextInt(100) < 50)
        {
            return DreamCategory.WARNING;
        }

        int fragments = companion != null ? companion.getFragmentCount() : 0;

        if (fragments >= 4)
        {
            return DreamCategory.LATE;
        }
        if (fragments >= 1)
        {
            return DreamCategory.MIDDLE;
        }
        return DreamCategory.EARLY;
    }

    /**
     * Выбирает случайный текст внутри категории, исключая прошлый last_dream
     * (если в категории больше одной строки). Случайный индекс берётся через
     * level.random.nextInt(candidates.size()), а не фиксированный get(0).
     *
     * @param level    серверный мир (его random)
     * @param category категория сна
     * @param data     persistent data игрока (оттуда читается last_dream)
     * @return выбранный текст сна
     */
    private static String chooseDreamText(ServerLevel level, DreamCategory category,
                                          CompoundTag data)
    {
        List<String> texts = category.texts;
        String lastDream = data.getString(KEY_LAST_DREAM);

        List<String> candidates = new ArrayList<>();

        // Исключаем прошлый текст, только если в категории больше одной строки.
        if (texts.size() > 1)
        {
            for (String text : texts)
            {
                if (!text.equals(lastDream))
                {
                    candidates.add(text);
                }
            }
        }

        // Страховка: если кандидатов не осталось (например, все строки совпали
        // с last_dream или в категории одна строка) — берём полный список.
        if (candidates.isEmpty())
        {
            candidates.addAll(texts);
        }

        int index = level.random.nextInt(candidates.size());
        return candidates.get(index);
    }

    /**
     * Ищет ближайшего спутника рядом с игроком (в радиусе COMPANION_RADIUS).
     *
     * @param level  серверный мир
     * @param player игрок
     * @return спутник рядом или null
     */
    private static CompanionEntity findNearbyCompanion(ServerLevel level, ServerPlayer player)
    {
        List<CompanionEntity> companions = level.getEntitiesOfClass(
                CompanionEntity.class,
                player.getBoundingBox().inflate(COMPANION_RADIUS)
        );
        if (companions.isEmpty())
        {
            return null;
        }
        return companions.get(0);
    }

    /**
     * Ищет ближайшего спутника в мире (для принудительного запуска без спутника рядом).
     *
     * @param level  серверный мир
     * @param player игрок
     * @return ближайший спутник или null, если спутников в мире нет
     */
    private static CompanionEntity findAnyCompanion(ServerLevel level, ServerPlayer player)
    {
        CompanionEntity nearest = null;
        double bestDistanceSqr = Double.MAX_VALUE;

        for (CompanionEntity companion : level.getEntities(ModEntities.COMPANION.get(), e -> true))
        {
            double distanceSqr = companion.distanceToSqr(player);
            if (distanceSqr < bestDistanceSqr)
            {
                bestDistanceSqr = distanceSqr;
                nearest = companion;
            }
        }
        return nearest;
    }

    /**
     * Ищет площадку для сцены на 6..12 блоков выше игрока (в первую очередь
     * пробуем +8), но не выше maxBuildHeight - 12. Чанк в выбранной точке
     * обязательно прогружается через level.getChunkAt(center).
     *
     * Если свободного места не нашлось — возвращает фиксированную точку
     * на 8 блоков выше (в допустимых пределах); её область всё равно будет
     * расчищена и восстановлена после сна.
     *
     * @param level серверный мир
     * @param sp    игрок
     * @return центр площадки (позиция ног игрока в сцене)
     */
    private static BlockPos findSceneCenter(ServerLevel level, ServerPlayer sp)
    {
        BlockPos base = sp.blockPosition();
        int minY = level.getMinBuildHeight() + SCENE_BOTTOM_MARGIN;
        int maxY = level.getMaxBuildHeight() - SCENE_TOP_MARGIN;

        for (int offset : SCENE_HEIGHT_OFFSETS)
        {
            int y = base.getY() + offset;
            if (y < minY || y > maxY)
            {
                continue;
            }

            BlockPos center = new BlockPos(base.getX(), y, base.getZ());

            // ОБЯЗАТЕЛЬНО прогружаем чанк до проверки блоков и телепортации.
            level.getChunkAt(center);

            if (isAreaClear(level, center))
            {
                return center;
            }
        }

        // Свободного места сверху нет — берём допустимую высоту +8 и
        // расчистим область при постройке (с сохранением оригиналов).
        int y = Math.min(maxY, Math.max(minY, base.getY() + 8));
        BlockPos center = new BlockPos(base.getX(), y, base.getZ());
        level.getChunkAt(center);
        return center;
    }

    /**
     * Проверяет, что над полом (dy 0..3) в области 5x5 только воздух.
     * Пол (dy = -1) не проверяется: он всё равно заменяется площадкой
     * и потом восстанавливается.
     *
     * @param level  серверный мир
     * @param center центр будущей площадки
     * @return true, если над полом свободно
     */
    private static boolean isAreaClear(ServerLevel level, BlockPos center)
    {
        for (int dx = -PLATFORM_RADIUS; dx <= PLATFORM_RADIUS; dx++)
        {
            for (int dz = -PLATFORM_RADIUS; dz <= PLATFORM_RADIUS; dz++)
            {
                for (int dy = 0; dy < SCENE_FREE_AIR_HEIGHT; dy++)
                {
                    if (!level.getBlockState(center.offset(dx, dy, dz)).isAir())
                    {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * Строит сцену сна, телепортирует игрока, показывает текст и планирует
     * нормальное завершение через duration тиков.
     *
     * Сессия уже лежит в ACTIVE_DREAMS, флаги dream_in_progress и
     * dream_just_started_until уже выставлены (см. tryStartDream).
     *
     * @param sp       серверный игрок
     * @param session  сессия сна
     * @param center   центр площадки
     * @param duration длительность сцены в тиках
     */
    private static void startScene(ServerPlayer sp, DreamSession session,
                                   BlockPos center, int duration)
    {
        ServerLevel level = session.level;
        MinecraftServer server = level.getServer();
        if (server == null)
        {
            abortDream(sp);
            return;
        }

        // Чанк уже прогружен в findSceneCenter, но вызовем ещё раз на всякий случай.
        level.getChunkAt(center);

        // --- Площадка 5x5 (пол на y-1) и свободное место над ней (y..y+3) ---
        for (int dx = -PLATFORM_RADIUS; dx <= PLATFORM_RADIUS; dx++)
        {
            for (int dz = -PLATFORM_RADIUS; dz <= PLATFORM_RADIUS; dz++)
            {
                // Пол: шахматный узор из тёмного камня.
                BlockPos floorPos = center.offset(dx, -1, dz);
                BlockState floorState = (Math.floorMod(dx + dz, 2) == 0)
                        ? Blocks.DEEPSLATE_BRICKS.defaultBlockState()
                        : Blocks.BLACKSTONE.defaultBlockState();
                replaceDreamBlock(level, session, floorPos, floorState);

                // Над полом расчищаем воздух, чтобы игрок не задохнулся,
                // если сцена попала внутрь горы или подземелья.
                for (int dy = 0; dy < SCENE_FREE_AIR_HEIGHT; dy++)
                {
                    BlockPos airPos = center.offset(dx, dy, dz);
                    if (!level.getBlockState(airPos).isAir())
                    {
                        replaceDreamBlock(level, session, airPos, Blocks.AIR.defaultBlockState());
                    }
                }
            }
        }

        final double sceneX = center.getX() + 0.5D;
        final double sceneY = center.getY();
        final double sceneZ = center.getZ() + 0.5D;

        // --- Скрытно телепортируем игрока ---
        // Сначала темнота/слепота, чтобы скрыть момент переноса.
        sp.addEffect(new MobEffectInstance(MobEffects.DARKNESS, 140, 0, false, false, false));
        sp.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, 30, 0, false, false, false));

        sp.teleportTo(level, sceneX, sceneY, sceneZ, session.returnYaw, session.returnPitch);
        sp.setDeltaMovement(Vec3.ZERO);
        sp.fallDistance = 0.0F;
        session.sceneEntered = true;

        // Страховка на время сцены: медленное падение и сопротивление урону.
        sp.addEffect(new MobEffectInstance(MobEffects.SLOW_FALLING, 200, 0, false, false, false));
        sp.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 100, 4, false, false, false));

        // Направление взгляда по горизонтали (без учёта наклона головы).
        Vec3 look = Vec3.directionFromRotation(0.0F, session.returnYaw);
        Vec3 horizontal = new Vec3(look.x, 0.0D, look.z);
        if (horizontal.lengthSqr() < 1.0E-4D)
        {
            horizontal = new Vec3(0.0D, 0.0D, 1.0D);
        }
        else
        {
            horizontal = horizontal.normalize();
        }

        // --- Силуэты, частицы и звуки категории ---
        spawnCategorySilhouettes(level, session, horizontal, sceneX, sceneY, sceneZ);
        spawnCategoryParticles(level, session.category, sceneX, sceneY, sceneZ);
        playCategoryStartSounds(level, session.category, sceneX, sceneY, sceneZ);

        // --- Парящий текст над площадкой ---
        // В 1.20.1 сеттеры TextDisplay (setText, setBillboardConstraints и т.п.)
        // закрытые (private), поэтому используем разрешённый фолбэк:
        // невидимую ArmorStand с видимым customName.
        ArmorStand hologram = new ArmorStand(EntityType.ARMOR_STAND, level);
        hologram.moveTo(sceneX, sceneY + 2.6D, sceneZ, session.returnYaw + 180.0F, 0.0F);
        hologram.setNoGravity(true);
        hologram.setInvulnerable(true);
        hologram.setSilent(true);
        hologram.setInvisible(true);
        hologram.setCustomNameVisible(true);
        hologram.setCustomName(Component.literal("§d§o" + session.dreamText));
        level.addFreshEntity(hologram);
        session.tempEntities.add(hologram.getUUID());
        session.hologramId = hologram.getUUID();

        final int baseTick = server.getTickCount();

        // T+10: текст сна обязательно приходит игроку в чат, даже если
        // парящий текст над площадкой не попал в поле зрения.
        server.tell(new TickTask(baseTick + CHAT_TEXT_DELAY_TICKS, () ->
        {
            if (!isActive(session))
            {
                return;
            }
            if (!sp.isRemoved())
            {
                sp.sendSystemMessage(Component.literal("§5§o=== Сон ==="));
                sp.sendSystemMessage(Component.literal("§5§o" + session.dreamText));
            }
        }));

        // Финальный акцент: текст становится ярче, вокруг игрока вспыхивают
        // частицы и звучит короткий звук категории.
        int accentOffset = Math.min(80, Math.max(CHAT_TEXT_DELAY_TICKS + 5, duration - 5));
        server.tell(new TickTask(baseTick + accentOffset, () ->
        {
            if (!isActive(session))
            {
                return;
            }
            ArmorStand textStand = getHologram(session);
            if (textStand != null)
            {
                textStand.setCustomName(Component.literal("§5§o" + session.dreamText));
            }
            spawnFinalAccentParticles(level, session.category,
                    sp.getX(), sp.getY() + 1.0D, sp.getZ());
            playCategoryFinalSound(level, session.category,
                    sp.getX(), sp.getY(), sp.getZ());
        }));

        // Каждые 20 тиков (1 секунду) обновляем атмосферные частицы,
        // а раз в 2 секунды добавляем тихий фоновый звук.
        for (int offset = 20; offset < duration; offset += 20)
        {
            final int step = offset;
            server.tell(new TickTask(baseTick + step, () ->
            {
                if (!isActive(session))
                {
                    return;
                }
                spawnCategoryParticles(level, session.category, sceneX, sceneY, sceneZ);
                if (step % 40 == 0)
                {
                    playCategoryAmbientSound(level, session.category, sceneX, sceneY, sceneZ);
                }
            }));
        }

        // T+duration: НОРМАЛЬНОЕ завершение сна.
        // В try/finally: даже при исключении флаг и запись в ACTIVE_DREAMS
        // очищаются, чтобы сон не «залип» и не зациклился.
        server.tell(new TickTask(baseTick + duration, () ->
        {
            if (!isActive(session))
            {
                return;
            }
            try
            {
                finishDream(session);
            }
            finally
            {
                session.finished = true;
                ACTIVE_DREAMS.remove(sp.getUUID(), session);
                sp.getPersistentData().putBoolean(KEY_DREAM_IN_PROGRESS, false);
            }
        }));
    }

    /**
     * Заменяет блок в сцене, запомнив его исходное состояние для восстановления.
     *
     * @param level    серверный мир
     * @param session  сессия сна
     * @param pos      позиция блока
     * @param newState новое состояние блока
     */
    private static void replaceDreamBlock(ServerLevel level, DreamSession session,
                                          BlockPos pos, BlockState newState)
    {
        BlockPos immutablePos = pos.immutable();
        BlockState oldState = level.getBlockState(immutablePos);
        // putIfAbsent: если позиция уже запоминалась, сохраняем самый первый вариант.
        session.replacedBlocks.putIfAbsent(immutablePos, oldState);
        level.setBlock(immutablePos, newState, 3);
    }

    /**
     * Проверяет, что сессия всё ещё активна и не была завершена/заменена.
     *
     * @param session сессия сна
     * @return true, если сцену ещё можно обновлять
     */
    private static boolean isActive(DreamSession session)
    {
        return session != null && !session.finished
                && ACTIVE_DREAMS.get(session.player.getUUID()) == session;
    }

    /**
     * Возвращает ArmorStand-«голограмму» активной сессии по её UUID
     * (или null, если сущность уже удалена/мир выгружен).
     *
     * @param session сессия сна
     * @return ArmorStand с текстом или null
     */
    private static ArmorStand getHologram(DreamSession session)
    {
        if (session.hologramId == null)
        {
            return null;
        }
        Entity entity = session.level.getEntity(session.hologramId);
        if (entity instanceof ArmorStand stand && stand.isAlive())
        {
            return stand;
        }
        return null;
    }

    // ---------------------------------------------------------------------
    // Силуэты и экипировка
    // ---------------------------------------------------------------------

    /**
     * Создаёт силуэты сцены. Количество и броня зависят от категории сна.
     *
     * @param level      серверный мир
     * @param session    сессия сна
     * @param horizontal горизонтальное направление взгляда игрока
     * @param sceneX     центр площадки X
     * @param sceneY     уровень ног игрока
     * @param sceneZ     центр площадки Z
     */
    private static void spawnCategorySilhouettes(ServerLevel level, DreamSession session,
                                                 Vec3 horizontal, double sceneX,
                                                 double sceneY, double sceneZ)
    {
        float frontYaw = session.returnYaw + 180.0F;

        switch (session.category)
        {
            case EARLY ->
            {
                // Тёмный силуэт в чёрной кожаной броне.
                ArmorStand dark = createSilhouette(level,
                        sceneX + horizontal.x * 3.0D, sceneY,
                        sceneZ + horizontal.z * 3.0D, frontYaw);
                equipLeather(dark);
                spawnAndTrack(session, dark);
            }
            case MIDDLE ->
            {
                // Силуэт в незеритовой броне.
                ArmorStand dark = createSilhouette(level,
                        sceneX + horizontal.x * 3.0D, sceneY,
                        sceneZ + horizontal.z * 3.0D, frontYaw);
                equipNetherite(dark);
                spawnAndTrack(session, dark);
            }
            case LATE ->
            {
                // Два одинаковых силуэта: один впереди, второй — зеркально позади
                // игрока, лицом к нему.
                ArmorStand front = createSilhouette(level,
                        sceneX + horizontal.x * 3.0D, sceneY,
                        sceneZ + horizontal.z * 3.0D, frontYaw);
                equipNetherite(front);
                spawnAndTrack(session, front);

                ArmorStand mirror = createSilhouette(level,
                        sceneX - horizontal.x * 3.0D, sceneY,
                        sceneZ - horizontal.z * 3.0D, session.returnYaw);
                equipNetherite(mirror);
                spawnAndTrack(session, mirror);
            }
            case WARNING ->
            {
                // В тревожном сне — тёмная кожаная фигура чуть ближе к игроку
                // плюс тревожные частицы и звуки.
                ArmorStand dark = createSilhouette(level,
                        sceneX + horizontal.x * 2.8D, sceneY,
                        sceneZ + horizontal.z * 2.8D, frontYaw);
                equipLeather(dark);
                spawnAndTrack(session, dark);
            }
        }
    }

    /**
     * Создаёт и настраивает ArmorStand-силуэт.
     *
     * @param level серверный мир
     * @param x     координата X
     * @param y     координата Y (ноги)
     * @param z     координата Z
     * @param yaw   поворот по горизонтали
     * @return настроенный, но ещё не добавленный в мир силуэт
     */
    private static ArmorStand createSilhouette(ServerLevel level, double x, double y,
                                               double z, float yaw)
    {
        ArmorStand stand = new ArmorStand(EntityType.ARMOR_STAND, level);
        stand.moveTo(x, y, z, yaw, 0.0F);
        stand.setNoGravity(true);
        stand.setInvulnerable(true);
        stand.setSilent(true);
        stand.setShowArms(true);
        stand.setNoBasePlate(true);
        stand.setCustomNameVisible(false);
        return stand;
    }

    /**
     * Добавляет силуэт в мир и запоминает его UUID для удаления при завершении сцены.
     *
     * @param session сессия сна
     * @param stand   силуэт
     */
    private static void spawnAndTrack(DreamSession session, ArmorStand stand)
    {
        session.level.addFreshEntity(stand);
        session.tempEntities.add(stand.getUUID());
    }

    /**
     * Надевает на силуэт полный незеритовый комплект.
     *
     * @param stand силуэт
     */
    private static void equipNetherite(ArmorStand stand)
    {
        stand.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.NETHERITE_HELMET));
        stand.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.NETHERITE_CHESTPLATE));
        stand.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.NETHERITE_LEGGINGS));
        stand.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.NETHERITE_BOOTS));
    }

    /**
     * Надевает на силуэт полный кожаный комплект, окрашенный в чёрный цвет.
     *
     * @param stand силуэт
     */
    private static void equipLeather(ArmorStand stand)
    {
        stand.setItemSlot(EquipmentSlot.HEAD, paintBlack(new ItemStack(Items.LEATHER_HELMET)));
        stand.setItemSlot(EquipmentSlot.CHEST, paintBlack(new ItemStack(Items.LEATHER_CHESTPLATE)));
        stand.setItemSlot(EquipmentSlot.LEGS, paintBlack(new ItemStack(Items.LEATHER_LEGGINGS)));
        stand.setItemSlot(EquipmentSlot.FEET, paintBlack(new ItemStack(Items.LEATHER_BOOTS)));
    }

    /**
     * Красит кожаный предмет в чёрный цвет (0x000000) через NBT display/color.
     *
     * @param stack предмет брони
     * @return тот же предмет с тегом цвета
     */
    private static ItemStack paintBlack(ItemStack stack)
    {
        CompoundTag tag = stack.getOrCreateTag();
        CompoundTag display = tag.getCompound("display");
        display.putInt("color", 0x000000);
        tag.put("display", display);
        return stack;
    }

    // ---------------------------------------------------------------------
    // Частицы и звуки по категориям
    // ---------------------------------------------------------------------

    /**
     * Стартовые и фоновые частицы категории вокруг площадки.
     *
     * @param level    серверный мир
     * @param category категория сна
     * @param x        центр X
     * @param y        уровень ног игрока
     * @param z        центр Z
     */
    private static void spawnCategoryParticles(ServerLevel level, DreamCategory category,
                                               double x, double y, double z)
    {
        double py = y + 1.0D;
        switch (category)
        {
            case EARLY -> level.sendParticles(ParticleTypes.PORTAL,
                    x, py + 0.2D, z, 22, 1.6D, 1.0D, 1.6D, 0.05D);
            case MIDDLE ->
            {
                level.sendParticles(ParticleTypes.SCULK_SOUL,
                        x, py + 0.4D, z, 18, 1.5D, 1.0D, 1.5D, 0.02D);
                level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME,
                        x, py - 0.6D, z, 14, 1.5D, 0.3D, 1.5D, 0.01D);
            }
            case LATE ->
            {
                level.sendParticles(ParticleTypes.REVERSE_PORTAL,
                        x, py + 0.2D, z, 24, 1.8D, 1.0D, 1.8D, 0.04D);
                level.sendParticles(ParticleTypes.WHITE_ASH,
                        x, py + 0.3D, z, 26, 1.8D, 1.2D, 1.8D, 0.01D);
            }
            case WARNING ->
            {
                level.sendParticles(ParticleTypes.ANGRY_VILLAGER,
                        x, py + 0.6D, z, 12, 1.5D, 1.0D, 1.5D, 0.0D);
                level.sendParticles(ParticleTypes.SMOKE,
                        x, py, z, 24, 1.6D, 1.0D, 1.6D, 0.02D);
            }
        }
    }

    /**
     * Финальный акцент: частицы вокруг самого игрока.
     *
     * @param level    серверный мир
     * @param category категория сна
     * @param x        позиция игрока X
     * @param y        позиция игрока Y + 1
     * @param z        позиция игрока Z
     */
    private static void spawnFinalAccentParticles(ServerLevel level, DreamCategory category,
                                                  double x, double y, double z)
    {
        switch (category)
        {
            case EARLY -> level.sendParticles(ParticleTypes.PORTAL,
                    x, y, z, 30, 0.9D, 1.0D, 0.9D, 0.08D);
            case MIDDLE ->
            {
                level.sendParticles(ParticleTypes.SCULK_SOUL,
                        x, y, z, 20, 0.8D, 1.0D, 0.8D, 0.03D);
                level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME,
                        x, y - 0.4D, z, 18, 0.8D, 0.4D, 0.8D, 0.02D);
            }
            case LATE ->
            {
                level.sendParticles(ParticleTypes.REVERSE_PORTAL,
                        x, y, z, 28, 0.9D, 1.0D, 0.9D, 0.06D);
                level.sendParticles(ParticleTypes.WHITE_ASH,
                        x, y, z, 24, 1.0D, 1.2D, 1.0D, 0.02D);
            }
            case WARNING ->
            {
                level.sendParticles(ParticleTypes.ANGRY_VILLAGER,
                        x, y + 0.5D, z, 16, 0.9D, 1.0D, 0.9D, 0.0D);
                level.sendParticles(ParticleTypes.SMOKE,
                        x, y, z, 30, 1.0D, 1.2D, 1.0D, 0.03D);
            }
        }
    }

    /**
     * Стартовые звуки категории (в начале сцены).
     *
     * @param level    серверный мир
     * @param category категория сна
     * @param x        центр X
     * @param y        уровень ног игрока
     * @param z        центр Z
     */
    private static void playCategoryStartSounds(ServerLevel level, DreamCategory category,
                                                double x, double y, double z)
    {
        switch (category)
        {
            case EARLY -> level.playSound(null, x, y + 1.0D, z,
                    SoundEvents.AMBIENT_CAVE.value(), SoundSource.AMBIENT, 0.55F, 0.8F);
            case MIDDLE ->
            {
                level.playSound(null, x, y + 1.5D, z,
                        SoundEvents.ENDERMAN_STARE, SoundSource.HOSTILE, 0.5F, 0.7F);
                level.playSound(null, x, y + 2.0D, z,
                        SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.AMBIENT, 0.7F, 1.0F);
            }
            case LATE ->
            {
                level.playSound(null, x, y + 1.5D, z,
                        SoundEvents.BEACON_DEACTIVATE, SoundSource.AMBIENT, 0.6F, 0.8F);
                level.playSound(null, x, y + 1.0D, z,
                        SoundEvents.WARDEN_NEARBY_CLOSER, SoundSource.AMBIENT, 0.35F, 0.7F);
            }
            case WARNING ->
            {
                level.playSound(null, x, y + 1.0D, z,
                        SoundEvents.WOLF_GROWL, SoundSource.HOSTILE, 0.6F, 0.8F);
                level.playSound(null, x, y + 1.2D, z,
                        SoundEvents.VILLAGER_NO, SoundSource.NEUTRAL, 0.5F, 0.8F);
            }
        }
    }

    /**
     * Тихий фоновый звук категории (повторяется раз в 2 секунды).
     *
     * @param level    серверный мир
     * @param category категория сна
     * @param x        центр X
     * @param y        уровень ног игрока
     * @param z        центр Z
     */
    private static void playCategoryAmbientSound(ServerLevel level, DreamCategory category,
                                                 double x, double y, double z)
    {
        switch (category)
        {
            case EARLY -> level.playSound(null, x, y + 1.0D, z,
                    SoundEvents.AMBIENT_CAVE.value(), SoundSource.AMBIENT, 0.3F, 0.7F);
            case MIDDLE -> level.playSound(null, x, y + 1.5D, z,
                    SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.AMBIENT, 0.35F, 1.2F);
            case LATE -> level.playSound(null, x, y + 1.2D, z,
                    SoundEvents.WARDEN_NEARBY_CLOSER, SoundSource.AMBIENT, 0.25F, 0.7F);
            case WARNING -> level.playSound(null, x, y + 1.0D, z,
                    SoundEvents.WOLF_GROWL, SoundSource.HOSTILE, 0.3F, 0.7F);
        }
    }

    /**
     * Короткий звук финального акцента (уже вокруг игрока).
     *
     * @param level    серверный мир
     * @param category категория сна
     * @param x        позиция игрока X
     * @param y        позиция игрока Y
     * @param z        позиция игрока Z
     */
    private static void playCategoryFinalSound(ServerLevel level, DreamCategory category,
                                               double x, double y, double z)
    {
        switch (category)
        {
            case EARLY -> level.playSound(null, x, y + 1.0D, z,
                    SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.AMBIENT, 0.7F, 0.8F);
            case MIDDLE -> level.playSound(null, x, y + 1.5D, z,
                    SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.AMBIENT, 0.8F, 1.4F);
            case LATE -> level.playSound(null, x, y + 1.0D, z,
                    SoundEvents.WARDEN_NEARBY_CLOSER, SoundSource.AMBIENT, 0.5F, 1.0F);
            case WARNING -> level.playSound(null, x, y + 1.0D, z,
                    SoundEvents.VILLAGER_NO, SoundSource.NEUTRAL, 0.7F, 1.0F);
        }
    }

    // ---------------------------------------------------------------------
    // Завершение и отмена сцены
    // ---------------------------------------------------------------------

    /**
     * Нормальное завершение сна по таймеру:
     *  - возвращает игрока на returnPos/returnYaw/returnPitch;
     *  - восстанавливает блоки и удаляет временные сущности;
     *  - выдаёт SLOW_FALLING на 60 тиков;
     *  - записывает last_dream_time, last_dream_title, dream_history;
     *  - снимает dream_in_progress и удаляет сессию из ACTIVE_DREAMS;
     *  - ТОЛЬКО ЗДЕСЬ отправляет "Ты просыпаешься. Сон всё ещё перед глазами...".
     *
     * @param session сессия сна
     */
    private static void finishDream(DreamSession session)
    {
        ServerPlayer sp = session.player;

        // Возврат игрока, восстановление блоков и удаление сущностей.
        restoreDream(session, true);

        CompoundTag data = sp.getPersistentData();

        // Время последнего сна в тиках gameTime — для кулдауна.
        data.putLong(KEY_LAST_DREAM_TIME, session.level.getGameTime());
        data.putString(KEY_LAST_DREAM, session.dreamText);
        data.putString(KEY_LAST_DREAM_TITLE, session.category.title);
        appendDreamHistory(data, session.category.title, session.dreamText);

        // Снимаем флаг и убираем сессию (дублируем в finally у TickTask).
        data.putBoolean(KEY_DREAM_IN_PROGRESS, false);
        ACTIVE_DREAMS.remove(sp.getUUID(), session);

        if (!sp.isRemoved())
        {
            // Единственное место, где звучит сообщение о пробуждении.
            sp.sendSystemMessage(Component.literal(
                    "§5§oТы просыпаешься. Сон всё ещё перед глазами..."));
        }
    }

    /**
     * Восстанавливает исходное состояние после сцены:
     *  - возвращает все блоки из replacedBlocks;
     *  - удаляет все временные сущности по UUID из tempEntities;
     *  - возвращает игрока на returnPos + returnYaw/returnPitch;
     *  - снимает эффекты сцены; при normalEnd выдаёт SLOW_FALLING на 60 тиков.
     *
     * Все шаги выполняются во вложенных finally, чтобы даже ошибка на одном
     * этапе не оставила мир или игрока в сломанном состоянии.
     *
     * @param session   сессия сна
     * @param normalEnd true — обычное завершение по таймеру; false — abortDream
     */
    private static void restoreDream(DreamSession session, boolean normalEnd)
    {
        try
        {
            // 1. Восстанавливаем все изменённые блоки (пол и расчищенный воздух).
            for (Map.Entry<BlockPos, BlockState> entry : session.replacedBlocks.entrySet())
            {
                session.level.setBlock(entry.getKey(), entry.getValue(), 3);
            }
        }
        finally
        {
            session.replacedBlocks.clear();

            try
            {
                // 2. Удаляем временные сущности (силуэты и парящий текст) по UUID.
                for (UUID entityId : session.tempEntities)
                {
                    Entity entity = session.level.getEntity(entityId);
                    if (entity != null)
                    {
                        entity.discard();
                    }
                }
            }
            finally
            {
                session.tempEntities.clear();
                session.hologramId = null;

                // 3. Возвращаем игрока на исходную позицию и снимаем эффекты.
                ServerPlayer player = session.player;
                if (!player.isRemoved())
                {
                    // Эффекты сцены снимаем всегда, даже если телепорт не успел случиться.
                    player.removeEffect(MobEffects.DARKNESS);
                    player.removeEffect(MobEffects.BLINDNESS);
                    player.removeEffect(MobEffects.DAMAGE_RESISTANCE);
                    player.removeEffect(MobEffects.SLOW_FALLING);

                    if (session.sceneEntered)
                    {
                        player.teleportTo(session.level,
                                session.returnPos.getX() + 0.5D,
                                session.returnPos.getY(),
                                session.returnPos.getZ() + 0.5D,
                                session.returnYaw,
                                session.returnPitch);
                        player.setDeltaMovement(Vec3.ZERO);
                        player.fallDistance = 0.0F;

                        if (normalEnd)
                        {
                            // Медленное падение после возврата, чтобы игрок не разбился,
                            // если исходная позиция оказалась высоко или над пропастью.
                            player.addEffect(new MobEffectInstance(MobEffects.SLOW_FALLING, 60, 0));
                        }
                    }
                }
            }
        }
    }

    /**
     * Аварийно прерывает сон игрока (выход из игры, смерть, ручной сброс):
     *  - если есть активная сессия — восстанавливает блоки, удаляет сущности,
     *    возвращает игрока на returnPos;
     *  - снимает dream_in_progress и dream_just_started_until;
     *  - удаляет сессию из ACTIVE_DREAMS;
     *  - НЕ отправляет "Ты просыпаешься..." и НЕ планирует новый сон.
     *
     * НЕ вызывается из PlayerTickEvent и при обычном телепорте внутри сцены.
     * Безопасно вызывать даже если сцены нет (просто сбросит залипшие флаги).
     *
     * @param sp серверный игрок
     */
    public static void abortDream(ServerPlayer sp)
    {
        if (sp == null)
        {
            return;
        }

        UUID uuid = sp.getUUID();
        DreamSession session = ACTIVE_DREAMS.remove(uuid);

        try
        {
            if (session != null)
            {
                restoreDream(session, false);
            }
        }
        finally
        {
            if (session != null)
            {
                session.finished = true;
            }
            CompoundTag data = sp.getPersistentData();
            data.putBoolean(KEY_DREAM_IN_PROGRESS, false);
            data.putLong(KEY_DREAM_JUST_STARTED_UNTIL, 0L);
        }
    }

    /**
     * Добавляет запись о сне в dream_history (список строк NBT) в формате
     * "Категория|Текст сна" и оставляет только MAX_HISTORY (5) последних снов.
     *
     * @param playerData persistent data игрока
     * @param title      русское название категории
     * @param text       текст сна
     */
    private static void appendDreamHistory(CompoundTag playerData, String title, String text)
    {
        ListTag oldHistory = playerData.getList(KEY_DREAM_HISTORY, Tag.TAG_STRING);
        ListTag updated = new ListTag();

        // Оставляем не больше MAX_HISTORY - 1 старых записей, чтобы после
        // добавления новой получилось ровно не больше MAX_HISTORY.
        int keep = Math.max(0, oldHistory.size() - (MAX_HISTORY - 1));
        for (int i = oldHistory.size() - keep; i < oldHistory.size(); i++)
        {
            updated.add(StringTag.valueOf(oldHistory.getString(i)));
        }
        updated.add(StringTag.valueOf(title + "|" + text));

        playerData.put(KEY_DREAM_HISTORY, updated);
    }

    /**
     * Аварийная отмена сцены при выходе игрока из мира: возвращает игрока,
     * восстанавливает блоки/сущности и снимает флаги (без сообщения о пробуждении).
     *
     * @param event событие выхода игрока
     */
    @SubscribeEvent
    public void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event)
    {
        if (event.getEntity() instanceof ServerPlayer player)
        {
            abortDream(player);
        }
    }

    /**
     * Аварийная отмена сцены при смерти игрока во время видения.
     *
     * @param event событие смерти сущности
     */
    @SubscribeEvent
    public void onLivingDeath(LivingDeathEvent event)
    {
        if (event.getEntity() instanceof ServerPlayer player
                && (player.getPersistentData().getBoolean(KEY_DREAM_IN_PROGRESS)
                    || ACTIVE_DREAMS.containsKey(player.getUUID())))
        {
            abortDream(player);
        }
    }

    /**
     * Страховка при возрождении: если после смерти флаг dream_in_progress
     * всё ещё стоит или осталась сессия — аварийно завершаем сон.
     *
     * @param event событие возрождения игрока
     */
    @SubscribeEvent
    public void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event)
    {
        if (event.getEntity() instanceof ServerPlayer player
                && (player.getPersistentData().getBoolean(KEY_DREAM_IN_PROGRESS)
                    || ACTIVE_DREAMS.containsKey(player.getUUID())))
        {
            abortDream(player);
        }
    }

    /**
     * Страховка от «залипшего» флага: раз в 20 тиков проверяем, что у игрока
     * с dream_in_progress == true есть активная сессия именно в ACTIVE_DREAMS.
     * Если сессии нет (перезапуск сервера, потеря задачи и т.п.) — просто
     * сбрасываем флаг. abortDream здесь НЕ вызывается, поэтому во время
     * нормальной активной сцены этот обработчик ничего не трогает.
     *
     * @param event событие тика игрока
     */
    @SubscribeEvent
    public void onPlayerTick(TickEvent.PlayerTickEvent event)
    {
        // Событие приходит дважды за тик — обрабатываем только конец тика.
        if (event.phase != TickEvent.Phase.END)
        {
            return;
        }

        if (!(event.player instanceof ServerPlayer player))
        {
            return;
        }

        // Только серверный мир: на клиенте persistent data игрока нет.
        if (!(player.level() instanceof ServerLevel level))
        {
            return;
        }

        // Проверяем не каждый тик, а раз в 20 тиков (1 секунду).
        if (level.getGameTime() % STALE_FLAG_CHECK_INTERVAL != 0L)
        {
            return;
        }

        CompoundTag data = player.getPersistentData();
        if (data.getBoolean(KEY_DREAM_IN_PROGRESS)
                && !ACTIVE_DREAMS.containsKey(player.getUUID()))
        {
            // Только сбрасываем залипший флаг; abortDream не вызываем.
            data.putBoolean(KEY_DREAM_IN_PROGRESS, false);
            data.putLong(KEY_DREAM_JUST_STARTED_UNTIL, 0L);
        }
    }

    /**
     * Данные одной активной сессии сна.
     */
    private static final class DreamSession
    {
        /** Игрок, которому снится сон. */
        final ServerPlayer player;

        /** Мир, в котором построена сцена. */
        final ServerLevel level;

        /** Позиция, куда вернуть игрока после сна (его blockPosition до телепорта). */
        final BlockPos returnPos;

        /** Поворот по горизонтали для возврата. */
        final float returnYaw;

        /** Наклон головы для возврата. */
        final float returnPitch;

        /** Центр площадки сцены. */
        final BlockPos sceneCenter;

        /** Категория сна. */
        final DreamCategory category;

        /** Полный текст сна. */
        final String dreamText;

        /** Тик gameTime, на котором сон должен завершиться. */
        final long endTick;

        /** Изменённые блоки: позиция -> прежнее состояние (для восстановления). */
        final Map<BlockPos, BlockState> replacedBlocks = new LinkedHashMap<>();

        /** UUID временных сущностей сцены (силуэты, парящий текст). */
        final List<UUID> tempEntities = new ArrayList<>();

        /** UUID парящего текста (невидимая ArmorStand с видимым customName). */
        UUID hologramId;

        /** true — игрок уже был телепортирован в сцену (нужно вернуть обратно). */
        boolean sceneEntered = false;

        /** true — сессия уже завершена/отменена (защита от повторного выполнения). */
        boolean finished = false;

        DreamSession(ServerPlayer player, ServerLevel level, BlockPos returnPos,
                     float returnYaw, float returnPitch, BlockPos sceneCenter,
                     DreamCategory category, String dreamText, long endTick)
        {
            this.player = player;
            this.level = level;
            this.returnPos = returnPos;
            this.returnYaw = returnYaw;
            this.returnPitch = returnPitch;
            this.sceneCenter = sceneCenter;
            this.category = category;
            this.dreamText = dreamText;
            this.endTick = endTick;
        }
    }
}
