package com.example.echoandcompanion.entity;

import com.example.echoandcompanion.config.EchoConfig;
import com.example.echoandcompanion.core.ChatQueue;
import com.example.echoandcompanion.core.EchoEvent;
import com.example.echoandcompanion.core.EchoTrail;
import com.example.echoandcompanion.core.EchoTrailManager;
import com.example.echoandcompanion.core.MysteryFragment;
import com.example.echoandcompanion.core.Quest;
import com.example.echoandcompanion.core.QuestManager;
import com.example.echoandcompanion.event.MoodEffectsHandler;
import com.example.echoandcompanion.rumor.MobRumorStorage;
import com.example.echoandcompanion.rumor.Rumor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Спутник — дружелюбное существо, которое ходит за игроком,
 * «слышит» эхо-следы рядом с собой и превращает их в слухи.
 *
 * Наследуется от PathfinderMob: это моб, который умеет строить путь
 * к цели и имеет стандартный набор «целей» (Goals) поведения.
 *
 * Кроме слежения за игроком, спутник:
 *  - помнит слухи (MobRumorStorage) и реагирует на них доверием и настроением;
 *  - голодает, если его не кормить;
 *  - открывает фрагменты тайны (MysteryFragment) и запускает финал;
 *  - может уйти при низком доверии и вернуться через несколько игровых дней.
 */
public class CompanionEntity extends PathfinderMob
{
    /** Начальное доверие к игроку. */
    public static final int INITIAL_TRUST = 50;

    /** Максимальное доверие. */
    public static final int MAX_TRUST = 100;

    /** Радиус, в котором спутник замечает эхо-следы (24 блока). */
    private static final double TRAIL_RADIUS = 24.0;

    /**
     * Радиус, в котором спутник ищет ближайшего игрока (для уведомлений,
     * выдачи фрагментов, квестов и т.п.).
     *
     * ВАЖНО: для collectFromTrails этот радиус больше НЕ требует, чтобы след
     * принадлежал именно ближайшему игроку — подойдёт след любого игрока в радиусе 24.
     */
    private static final double OWNER_RADIUS = 32.0;

    /** Радиус, в котором спутник «слышит» слухи других мобов. */
    private static final double HEAR_MOB_RADIUS = 16.0;

    /** Радиус, в котором спутник сам делится слухами с мобами (12 блоков). */
    private static final double SPREAD_MOB_RADIUS = 12.0;

    /** Шанс, что спутник за очередную проверку (раз в 20 тиков) вообще поделится слухом (100%). */
    private static final int SPREAD_CHANCE_PERCENT = 100;

    /** Радиус, в котором спутник уведомляет ближайшего игрока о событиях. */
    private static final double NOTIFY_RADIUS = 64.0;

    /** Радиус поиска игрока при возврате (фактически — весь мир). */
    private static final double RETURN_SEARCH_RADIUS = 10000.0;

    /** Сколько тиков помнится серия убийств животных (5 минут). */
    private static final long KILL_MEMORY_TICKS = 6000L;

    /** Полные строки финального диалога — выводятся по очереди через TickTask. */
    private static final String[] FINAL_LINES = {
            "<Спутник> Я... я вспомнил.",
            "<Спутник> Ты был здесь раньше. До меня. До всего этого.",
            "<Спутник> Я ждал тебя. Не знал кого — но ждал.",
            "<Спутник> Теперь ты знаешь правду.",
            "<Спутник> Что ты выберешь?",
            "§7/companion choose bond — оставить навсегда",
            "§7/companion choose release — отпустить"
    };

    /**
     * Через сколько тиков от начала диалога показывать каждую строку FINAL_LINES.
     * Первые строки идут с интервалом 35 тиков (1.75 сек), последняя подсказка —
     * через 15 тиков после вопроса.
     */
    private static final int[] FINAL_LINE_OFFSETS = {0, 35, 70, 105, 140, 175, 190};

    /**
     * Ключи синхронизируемых данных сущности.
     * SynchedEntityData — это «общие» поля сущности, которые сервер автоматически
     * рассылает клиентам. Через них клиент знает настроение и доверие,
     * не имея доступа к серверной логике.
     */
    private static final EntityDataAccessor<Integer> DATA_MOOD =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.INT);

    private static final EntityDataAccessor<Integer> DATA_TRUST =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.INT);

    // ---------------------------------------------------------------------
    // Фрагменты тайны и финал
    // ---------------------------------------------------------------------

    /** Уже открытые фрагменты тайны. EnumSet — быстрый набор значений enum без дублей. */
    private final EnumSet<MysteryFragment> fragments = EnumSet.noneOf(MysteryFragment.class);

    /** Фрагмент, чью реплику нужно показать в следующем диалоге (или null). */
    private MysteryFragment pendingFragment = null;

    /** Как часто (в тиках) проверяем эхо-следы и слухи других мобов. */
    private int collectCooldown = 0;

    /** Сколько тиков подряд доверие держится ниже порога ухода. */
    private int lowTrustTicks = 0;

    /** Сколько эхо-следов спутник собрал лично (для FRAG_1_ECHO). */
    private int directEchoesSeen = 0;

    /** Сколько раз спутник «услышал» слухи от других мобов (для FRAG_2_MOB). */
    private int mobRumorsHeard = 0;

    /** Бывало ли доверие ниже 30 (для FRAG_3_TRUST). */
    private boolean hadLowTrust = false;

    /** Поднималось ли доверие выше 70 после того, как падало ниже 30 (для FRAG_3_TRUST). */
    private boolean hadHighAfterLow = false;

    /** Игровое время первого тика спутника (-1 — ещё не тикал; для FRAG_4_TRUTH). */
    private long firstSpawnTime = -1;

    /** Запущен ли финальный диалог. */
    private boolean finalTriggered = false;

    /** Выбор игрока в финале: null — ещё не выбран, "bond" — остаться, "release" — отпустить. */
    private String finalChoice = null;

    /** Сколько строк финала уже показано. */
    private int finalDialogueIndex = 0;

    /**
     * Идёт ли прямо сейчас пошаговое проигрывание финальных строк.
     * Runtime-флаг: после перезагрузки мира цепочка TickTask не продолжается,
     * поэтому при чтении NBT он сбрасывается в false.
     */
    private boolean finalPlaying = false;

    /**
     * Тик сервера (getTickCount), когда закончится текущее проигрывание
     * финальных строк. Runtime-значение, в NBT не сохраняется.
     */
    private long finalPlaybackEnd = 0;

    // ---------------------------------------------------------------------
    // Голод и серия убийств
    // ---------------------------------------------------------------------

    /**
     * Голод спутника: 0..100. Уменьшается на 1 каждые hungerInterval тиков.
     * Стартовое значение 70 (ниже порога сытости 85), чтобы квест
     * «Покорми Спутника» можно было выполнить сразу после появления спутника.
     */
    private int hunger = 70;

    /** Игровое время последнего уменьшения голода. */
    private long lastHungerTick = 0;

    /**
     * Моменты (игровое время) убийств животных, которые спутник «засёк».
     * Храним только события за последние 5 минут (6000 тиков).
     */
    private final Deque<Long> recentAnimalKills = new ArrayDeque<>();

    // ---------------------------------------------------------------------
    // Уход и возврат
    // ---------------------------------------------------------------------

    /** Ушёл ли спутник (телепортировался далеко и «ждёт» возвращения). */
    private boolean leaving = false;

    /** Игровое время ухода (-1 — не уходил). */
    private long leftAtTime = -1;

    /** Ушёл ли спутник из-за низкого доверия (true) или из-за выбора "release" (false). */
    private boolean leftByLowTrust = false;

    /** Позиция, откуда спутник ушёл (для дымных частиц). */
    private BlockPos lastLeavePos = null;

    // ---------------------------------------------------------------------
    // Ограничители роста доверия (защита от «накрутки»)
    // ---------------------------------------------------------------------

    /** Игровое время последней прибавки доверия за разговор (-99999 — ещё не было). */
    private long lastTalkTrustTime = -99999L;

    /** Игровое время последней прибавки доверия за кормление (-99999 — ещё не было). */
    private long lastFeedTrustTime = -99999L;

    /** Сколько доверия уже набрано за текущий игровой день. */
    private int trustGainedToday = 0;

    /** Номер игрового дня, для которого считается trustGainedToday (-1 — ещё не считали). */
    private long lastTrustResetDay = -1L;

    /** Говорили ли игроку в этом дне, что негативный слух не даёт доверию расти выше потолка. */
    private boolean negativeCapNotified = false;

    /**
     * Игровое время (в тиках) последнего ПКМ по спутнику.
     * Используется для универсального кулдауна взаимодействий (разговор, кормление,
     * опровержение слуха, финальные строки). -1000 — «ещё не взаимодействовали»,
     * чтобы первое же ПКМ сработало сразу.
     */
    private long lastInteractTime = -1000L;

    /**
     * Конструктор, который требует Minecraft.
     * EntityType.Builder.of(CompanionEntity::new, ...) вызывает именно его.
     *
     * @param entityType тип сущности (из реестра)
     * @param level      мир, в котором создаётся сущность
     */
    public CompanionEntity(EntityType<? extends CompanionEntity> entityType, Level level)
    {
        super(entityType, level);
        // setPersistenceRequired() запрещает мобу исчезать при выгрузке чанков
        // и при переходе мира в мирный режим. Спутник должен оставаться в мире.
        setPersistenceRequired();
    }

    /**
     * Создаёт «шаблон» атрибутов сущности.
     * Вызывается один раз при регистрации через EntityAttributeCreationEvent
     * в {@code EchoAndCompanion#onEntityAttributes}.
     *
     * @return построитель с максимальным здоровьем, скоростью и дальностью следования
     */
    public static AttributeSupplier.Builder createAttributes()
    {
        // Mob.createMobAttributes() уже содержит базовые атрибуты моба (в т.ч. MAX_HEALTH).
        // Повторное add(MAX_HEALTH, ...) заменяет значение по умолчанию на наше.
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 30.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.28D)
                .add(Attributes.FOLLOW_RANGE, 32.0D);
    }

    /**
     * Задаёт начальные значения синхронизируемых данных.
     * Вызывается один раз при создании сущности.
     */
    @Override
    protected void defineSynchedData()
    {
        super.defineSynchedData();
        // Стартовое состояние: спокоен, доверие 50.
        this.entityData.define(DATA_MOOD, CompanionMood.CALM.ordinal());
        this.entityData.define(DATA_TRUST, INITIAL_TRUST);
    }

    /**
     * Регистрирует цели (Goals) — простые «желания» моба, из которых выбирается поведение.
     * Чем меньше номер (приоритет), тем важнее цель:
     *   0 — не утонуть;
     *   1 — идти к ближайшему игроку;
     *   2 — бесцельно бродить;
     *   3 — смотреть на игрока;
     *   4 — оглядываться по сторонам.
     */
    @Override
    protected void registerGoals()
    {
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(1, new FollowPlayerGoal(this, 1.0D));
        this.goalSelector.addGoal(2, new WaterAvoidingRandomStrollGoal(this, 1.0D));
        this.goalSelector.addGoal(3, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(4, new RandomLookAroundGoal(this));
    }

    // ---------------------------------------------------------------------
    // Тик: голод, сбор следов/слухов, фрагменты, уход и возврат
    // ---------------------------------------------------------------------

    /**
     * Вызывается каждый тик (20 раз в секунду) и на клиенте, и на сервере.
     * Вся логика — только на сервере.
     */
    @Override
    public void tick()
    {
        super.tick();

        // На клиенте нет ни менеджера следов, ни слухов — выходим.
        if (this.level().isClientSide())
        {
            return;
        }

        // Работаем только с серверным миром.
        if (!(this.level() instanceof ServerLevel level))
        {
            return;
        }

        long gameTime = level.getGameTime();

        // --- Время первого тика (нужно для FRAG_4_TRUTH) ---
        if (firstSpawnTime < 0)
        {
            firstSpawnTime = gameTime;
        }

        // --- Голод ---
        // Раз в hungerInterval тиков (по умолчанию 1200 = 1 минута) голод падает на 1.
        if (gameTime - lastHungerTick > EchoConfig.HUNGER_INTERVAL.get())
        {
            lastHungerTick = gameTime;
            hunger = Math.max(0, hunger - 1);

            // Если голод совсем низкий — раз в 2400 тиков (2 минуты) жалуемся ближайшему игроку.
            if (hunger < 30 && gameTime % 2400 == 0)
            {
                Player nearest = level.getNearestPlayer(this, OWNER_RADIUS);
                if (nearest != null)
                {
                    sendQueued(nearest, "<Спутник> Я голоден...");
                }
            }
        }

        // --- Сбор эхо-следов и слухов других мобов: раз в 20 тиков (1 секунда) ---
        if (collectCooldown > 0)
        {
            collectCooldown--;
        }
        else
        {
            collectCooldown = 20;
            collectFromTrails(level);
            collectFromMobs(level);
            // Спутник сам делится слухами с мобами рядом (случайный слух, до 5 мобов в радиусе 12).
            spreadRumorsBiased(level);
            // Проверяем условия фрагментов сразу после сбора.
            tryGrantFragments(level);
        }

        // --- Уход при низком доверии ---
        // Условия, при которых уходить нельзя:
        //  - финальный диалог запущен, но выбор ещё не сделан (finalPending);
        //  - выбран "bond" (остаться) или "release" (отпустить — им занимается startLeaving);
        //  - спутник уже ушёл.
        boolean finalPending = finalTriggered && finalChoice == null;
        boolean bondChosen = "bond".equals(finalChoice);
        boolean releaseChosen = "release".equals(finalChoice);

        if (!leaving && !finalPending && !bondChosen && !releaseChosen
                && getTrust() < EchoConfig.LEAVE_THRESHOLD.get())
        {
            lowTrustTicks++;
            if (lowTrustTicks >= EchoConfig.LEAVE_TICKS.get())
            {
                // Доверие держится ниже порога достаточно долго — уходим.
                lowTrustTicks = 0;
                startLeaving();
            }
        }
        else
        {
            // Доверие выправилось (или уход запрещён) — отсчёт начинается заново.
            lowTrustTicks = 0;
        }

        // --- Выбран выбор "release" — уходим навсегда (страховка, если ещё не ушли) ---
        if (releaseChosen && !leaving)
        {
            startLeaving();
        }

        // --- Автовозврат: раз в 200 тиков (10 секунд) ---
        if (gameTime % 200 == 0)
        {
            tryAutoReturn(level);
        }

        // --- Дым на месте ухода: раз в 100 тиков (5 секунд) ---
        if (leaving && lastLeavePos != null && gameTime % 100 == 0)
        {
            // sendParticles(тип, x, y, z, количество, разброс X, Y, Z, скорость)
            level.sendParticles(
                    ParticleTypes.SMOKE,
                    lastLeavePos.getX() + 0.5,
                    lastLeavePos.getY() + 1.0,
                    lastLeavePos.getZ() + 0.5,
                    3, 0.2D, 0.2D, 0.2D, 0.01D
            );
        }

        // --- Подсказка в action bar (строка над хотбаром): раз в 100 тиков (5 секунд) ---
        // Показываем ближайшему игроку в радиусе 16 блоков текущую цель или подсказку.
        if (gameTime % 100 == 0 && level.getNearestPlayer(this, 16.0D) instanceof ServerPlayer sp)
        {
            Quest current = QuestManager.getCurrentQuest(sp);

            if (current != null)
            {
                // Текущий квест.
                ChatQueue.actionBar(sp,
                        "§6Цель: §f" + current.getTitle() + " §7— " + current.getShortDesc());
            }
            else if (getHunger() < 30)
            {
                // Квесты пройдены, но спутник голоден.
                ChatQueue.actionBar(sp, "§eСпутник голоден. Дай ему еду.");
            }
            else if (getMood() == CompanionMood.OFFENDED && getTrust() < 20)
            {
                // Спутник сильно обижен — подсказываем, как исправить.
                ChatQueue.actionBar(sp, "§cСпутник обижен. Покорми или опровергни слух (Shift+ПКМ).");
            }
            else if (getTrust() >= 80 && !finalTriggered && fragments.size() >= MysteryFragment.values().length)
            {
                // Все условия финала выполнены — подсказываем, что делать.
                ChatQueue.actionBar(sp, "§6ПКМ по Спутнику — что-то изменилось.");
            }
        }
    }

    /**
     * Ищет эхо-следы рядом со спутником и превращает их в слухи.
     * След «поглощается» (consumed = true), чтобы не обрабатываться повторно.
     *
     * Радиус поиска — 24 блока. След берётся от ЛЮБОГО игрока: раньше требовалось,
     * чтобы автор следа совпадал с ближайшим к спутнику игроком, и при малейшем
     * расхождении (спутник отстал, рядом другой игрок) след просто игнорировался.
     *
     * @param level серверный мир
     */
    private void collectFromTrails(ServerLevel level)
    {
        // Все следы в радиусе 24 блоков от спутника.
        List<EchoTrail> trails = EchoTrailManager.get(level).getNearby(this.blockPosition(), TRAIL_RADIUS);
        if (trails.isEmpty())
        {
            return;
        }

        // UUID всех игроков, которые находятся в радиусе 24 блоков от спутника.
        // След принимается, только если его оставил один из этих игроков.
        Set<UUID> nearbyPlayerIds = new HashSet<>();
        List<Player> nearbyPlayers = level.getEntitiesOfClass(
                Player.class,
                this.getBoundingBox().inflate(TRAIL_RADIUS)
        );
        for (Player nearbyPlayer : nearbyPlayers)
        {
            nearbyPlayerIds.add(nearbyPlayer.getUUID());
        }

        for (EchoTrail trail : trails)
        {
            // След уже кем-то поглощён — пропускаем.
            if (trail.isConsumed())
            {
                continue;
            }

            // След должен принадлежать игроку, который находится рядом со спутником.
            if (trail.getPlayerId() == null || !nearbyPlayerIds.contains(trail.getPlayerId()))
            {
                continue;
            }

            // У спутника уже есть слух об этом же событии от этого же игрока?
            Rumor existing = findRumor(trail.getEvent(), trail.getPlayerId());
            if (existing != null)
            {
                // Новый слух не создаём (дубликаты не нужны), но для убийства животного
                // всё равно сообщаем applyRumorEffect: он ведёт счёт серии убийств
                // (recentAnimalKills), чтобы сработал порог «хватит убивать без причины».
                if (trail.getEvent() == EchoEvent.KILL_ANIMAL)
                {
                    applyRumorEffect(existing);
                }
                trail.setConsumed(true);
                continue;
            }

            // Создаём слух: спутник сам был свидетелем (directWitness = true),
            // надёжность 80, источник — сам спутник, тип источника — его registry id.
            Rumor rumor = new Rumor(
                    trail.getEvent(),
                    trail.getPlayerId(),
                    this.getUUID(),
                    EntityType.getKey(this.getType()).toString(),
                    80,
                    true
            );

            // Запоминаем слух (он сохранится в persistent data спутника).
            MobRumorStorage.addRumor(this, rumor);

            // Счётчик личных наблюдений (для FRAG_1_ECHO).
            directEchoesSeen++;

            // Применяем к себе эффект слуха: меняем доверие и настроение.
            applyRumorEffect(rumor);

            // След больше не нужно обрабатывать.
            trail.setConsumed(true);
        }
    }

    /**
     * Слушает слухи других мобов поблизости: за каждого моба-источника,
     * у которого есть хотя бы один слух, увеличивает счётчик mobRumorsHeard
     * (нужен для фрагмента FRAG_2_MOB).
     *
     * @param level серверный мир
     */
    private void collectFromMobs(ServerLevel level)
    {
        // Другие живые мобы в радиусе 16 блоков (себя не считаем).
        List<Mob> mobs = level.getEntitiesOfClass(
                Mob.class,
                this.getBoundingBox().inflate(HEAR_MOB_RADIUS),
                m -> m != this && m.isAlive()
        );

        for (Mob source : mobs)
        {
            // Если у моба-источника есть слухи — спутник «услышал» его.
            if (!MobRumorStorage.getRumors(source).isEmpty())
            {
                mobRumorsHeard++;
            }
        }
    }

    /**
     * Спутник делится своими слухами с мобами в радиусе 12 блоков.
     *
     * Схема без каких-либо ограничений по доверию (trust) и финальному выбору:
     *   1. Метод вызывается раз в 20 тиков (из {@link #tick()}); шанс распространения 100%.
     *   2. Берётся список слухов из MobRumorStorage.getRumors(this). Если он пуст — выходим.
     *   3. Из слухов спутника выбирается один случайный (не опровергнутый и не подавленный).
     *   4. Находятся все живые мобы в радиусе 12 блоков (кроме самого спутника).
     *   5. Каждому из них передаётся копия слуха, если у получателя ещё нет слуха
     *      с тем же событием и тем же игроком. Копия получает пониженную надёжность
     *      и нового «источника» (см. Rumor.copyForTransfer).
     *
     * @param level серверный мир
     */
    private void spreadRumorsBiased(ServerLevel level)
    {
        // Шанс 100%: nextInt(100) даёт 0..99, поэтому проверка всегда проходит.
        if (level.random.nextInt(100) >= SPREAD_CHANCE_PERCENT)
        {
            return;
        }

        List<Rumor> ownRumors = MobRumorStorage.getRumors(this);
        if (ownRumors.isEmpty())
        {
            return;
        }

        long now = level.getGameTime();

        // Оставляем только слухи, которые можно рассказывать:
        // не опровергнутые (denied) и не подавленные (suppressed).
        List<Rumor> candidates = new ArrayList<>();
        for (Rumor rumor : ownRumors)
        {
            if (!rumor.isDenied() && !rumor.isSuppressed(now))
            {
                candidates.add(rumor);
            }
        }
        if (candidates.isEmpty())
        {
            return;
        }

        // Один случайный слух на эту проверку.
        Rumor chosen = candidates.get(level.random.nextInt(candidates.size()));

        // Все живые мобы в радиусе 12 блоков (себя не считаем, мёртвых не слушаем).
        // Ограничения по количеству целей нет: слух уходит каждому подходящему мобу.
        List<Mob> targets = level.getEntitiesOfClass(
                Mob.class,
                this.getBoundingBox().inflate(SPREAD_MOB_RADIUS),
                m -> m != this && m.isAlive()
        );

        for (Mob target : targets)
        {
            // Дедупликация: если у получателя уже есть слух с тем же событием
            // от того же игрока — второй раз не передаём.
            boolean alreadyKnown = false;
            for (Rumor existing : MobRumorStorage.getRumors(target))
            {
                if (existing.getEvent() == chosen.getEvent()
                        && Objects.equals(existing.getPlayerId(), chosen.getPlayerId()))
                {
                    alreadyKnown = true;
                    break;
                }
            }
            if (alreadyKnown)
            {
                continue;
            }

            // Копия слуха: новый «источник» — получатель, надёжность снижена,
            // directWitness = false (см. Rumor.copyForTransfer).
            MobRumorStorage.addRumor(target, chosen.copyForTransfer(target.getUUID()));
        }
    }

    /**
     * Ищет у спутника слух с указанным событием и игроком.
     *
     * @param event    тип события
     * @param playerId UUID игрока
     * @return найденный слух или null
     */
    private Rumor findRumor(EchoEvent event, UUID playerId)
    {
        for (Rumor rumor : MobRumorStorage.getRumors(this))
        {
            if (rumor.getEvent() == event && Objects.equals(rumor.getPlayerId(), playerId))
            {
                return rumor;
            }
        }
        return null;
    }

    /**
     * Применяет к спутнику эффект узнанного слуха.
     *
     * Особый случай — KILL_ANIMAL (охота):
     *   Спутник понимает, что иногда мясо нужно (первое убийство за 5 минут),
     *   но серия из большого числа убийств (больше overkillThreshold) злит его.
     *
     * Остальные события:
     *   плохие (вес > 0): доверие падает на вес × 2; trust < 30 → OFFENDED, иначе ANXIOUS;
     *   хорошие (вес < 0): доверие растёт на |вес|; trust > 70 → HAPPY, иначе CALM.
     *
     * @param rumor полученный слух
     */
    private void applyRumorEffect(Rumor rumor)
    {
        EchoEvent event = rumor.getEvent();
        int weight = event.getWeight();

        // --- Особый случай: убийство жителя ---
        // Самое тяжёлое преступление: фиксированный штраф 15 и полное разочарование.
        if (event == EchoEvent.KILL_VILLAGER)
        {
            addTrust(-15);
            setMood(CompanionMood.OFFENDED);
            updateTrustHistory();
            return;
        }

        // --- Особый случай: убийство животного ---
        if (event == EchoEvent.KILL_ANIMAL)
        {
            long gameTime = this.level().getGameTime();

            // Запоминаем момент убийства и выкидываем всё старше 5 минут (6000 тиков).
            recentAnimalKills.addLast(gameTime);
            while (!recentAnimalKills.isEmpty() && gameTime - recentAnimalKills.peekFirst() > KILL_MEMORY_TICKS)
            {
                recentAnimalKills.pollFirst();
            }

            int threshold = EchoConfig.OVERKILL_THRESHOLD.get();

            // Слишком много убийств за 5 минут — спутник злится и теряет доверие.
            if (recentAnimalKills.size() > threshold)
            {
                addTrust(-8);
                setMood(CompanionMood.OFFENDED);
                notifyNearest("<Спутник> Хватит убивать без причины.");
                updateTrustHistory();
                return;
            }

            // Первое убийство за 5 минут — спутник понимает: тебе нужно есть.
            if (recentAnimalKills.size() == 1)
            {
                notifyNearest("<Спутник> Я понимаю, тебе нужно есть.");
                updateTrustHistory();
                return;
            }

            // 2..threshold убийств — без штрафа и без сообщений.
            updateTrustHistory();
            return;
        }

        // --- Остальные события ---
        if (weight > 0)
        {
            addTrust(-weight * 2);
            setMood(getTrust() < 30 ? CompanionMood.OFFENDED : CompanionMood.ANXIOUS);
        }
        else if (weight < 0)
        {
            addTrust(-weight);
            setMood(getTrust() > 70 ? CompanionMood.HAPPY : CompanionMood.CALM);
        }

        updateTrustHistory();
    }

    /**
     * Запоминает «историю доверия» для фрагмента FRAG_3_TRUST:
     * доверие падало ниже 25, а потом поднималось выше 60
     * (эти же пороги указаны в подсказке фрагмента «Возвращение»).
     */
    private void updateTrustHistory()
    {
        if (getTrust() < 25)
        {
            hadLowTrust = true;
        }
        if (hadLowTrust && getTrust() > 60)
        {
            hadHighAfterLow = true;
        }
    }

    /**
     * Отправляет сообщение ближайшему игроку в радиусе 64 блоков через общую
     * очередь чата (ChatQueue) — сообщения не слипаются и идут с интервалом 1.5 сек.
     *
     * @param text готовый текст сообщения
     */
    private void notifyNearest(String text)
    {
        if (!(this.level() instanceof ServerLevel level))
        {
            return;
        }
        Player nearest = level.getNearestPlayer(this, NOTIFY_RADIUS);
        if (nearest != null)
        {
            sendQueued(nearest, text);
        }
    }

    /**
     * Отправляет сообщение ближайшему игроку немедленно, минуя очередь.
     * Используется только для критичных финальных строк.
     *
     * @param text готовый текст сообщения
     */
    private void notifyNearestImmediate(String text)
    {
        if (!(this.level() instanceof ServerLevel level))
        {
            return;
        }
        Player nearest = level.getNearestPlayer(this, NOTIFY_RADIUS);
        if (nearest != null)
        {
            sendImmediate(nearest, text);
        }
    }

    /**
     * Отправляет сообщение игроку через очередь чата (не чаще раза в 1.5 сек).
     * Если игрок не серверный (на всякий случай) — шлёт напрямую.
     *
     * @param player игрок-получатель
     * @param text   готовый текст
     */
    private static void sendQueued(Player player, String text)
    {
        if (player instanceof ServerPlayer serverPlayer)
        {
            ChatQueue.enqueue(serverPlayer, text, false);
        }
        else
        {
            player.sendSystemMessage(Component.literal(text));
        }
    }

    /**
     * Отправляет сообщение игроку немедленно, минуя очередь чата.
     *
     * @param player игрок-получатель
     * @param text   готовый текст
     */
    private static void sendImmediate(Player player, String text)
    {
        if (player instanceof ServerPlayer serverPlayer)
        {
            ChatQueue.enqueueImmediate(serverPlayer, text);
        }
        else
        {
            player.sendSystemMessage(Component.literal(text));
        }
    }

    // ---------------------------------------------------------------------
    // Фрагменты тайны
    // ---------------------------------------------------------------------

    /**
     * @param fragment проверяемый фрагмент
     * @return true, если фрагмент уже открыт
     */
    public boolean hasFragment(MysteryFragment fragment)
    {
        return fragments.contains(fragment);
    }

    /**
     * @return количество открытых фрагментов тайны (0..4)
     */
    public int getFragmentCount()
    {
        return fragments.size();
    }

    /**
     * Открывает фрагмент тайны (если он ещё не открыт).
     *
     * @param fragment фрагмент, который нужно открыть
     */
    public void grantFragment(MysteryFragment fragment)
    {
        if (fragment == null)
        {
            return;
        }

        // add возвращает false, если такой фрагмент уже был — тогда ничего не делаем.
        if (fragments.add(fragment))
        {
            // Реплика фрагмента будет показана в следующем разговоре со спутником.
            pendingFragment = fragment;

            // В мире появляется невидимая табличка с текстом фрагмента.
            spawnPhysicalFragment(fragment);

            // Уведомляем ближайшего игрока: название фрагмента и его текст.
            notifyNearest("§5✦ Открыт фрагмент тайны: §d" + fragment.getTitle());
            notifyNearest("§7§o" + fragment.getLine());

            // Сообщаем прогресс квестовой цепочке (Q4 — первый фрагмент, Q5 — все четыре).
            if (this.level() instanceof ServerLevel serverLevel)
            {
                ServerPlayer nearestServerPlayer = getNearestServerPlayer(serverLevel, OWNER_RADIUS);
                if (nearestServerPlayer != null)
                {
                    QuestManager.setFragmentCount(nearestServerPlayer, fragments.size());
                }
            }

            // Особые сообщения для первого и для последнего (четвёртого) фрагмента.
            if (fragments.size() == 1)
            {
                notifyNearest("§5✦ Открыт первый фрагмент тайны.");
            }
            if (fragments.size() == 4)
            {
                notifyNearest("§5✦ Все 4 фрагмента собраны. Доведи доверие до 80+ и поговори со Спутником.");
            }

            // Звук открытия фрагмента.
            MoodEffectsHandler.playFragmentSound(this);
        }
    }

    /**
     * Возвращает ближайшего к спутнику серверного игрока в указанном радиусе
     * (или null, если игрока рядом нет).
     * getNearestPlayer возвращает Player; проверяем, что это именно ServerPlayer,
     * чтобы можно было безопасно работать с persistent data и командами.
     *
     * @param level  серверный мир
     * @param radius радиус поиска в блоках
     * @return ближайший ServerPlayer или null
     */
    private ServerPlayer getNearestServerPlayer(ServerLevel level, double radius)
    {
        Player nearest = level.getNearestPlayer(this, radius);
        if (nearest instanceof ServerPlayer serverPlayer)
        {
            return serverPlayer;
        }
        return null;
    }

    /**
     * Возвращает реплику только что открытого фрагмента (и сбрасывает её),
     * либо null, если новых фрагментов нет.
     *
     * @return строка-реплика или null
     */
    public String consumePendingFragmentLine()
    {
        if (pendingFragment == null)
        {
            return null;
        }
        String line = pendingFragment.getLine();
        pendingFragment = null;
        return line;
    }

    /**
     * Создаёт в мире невидимый ArmorStand с текстом фрагмента.
     * Через 6000 тиков (5 минут) табличка удаляется.
     *
     * @param fragment фрагмент, чей текст показываем
     */
    private void spawnPhysicalFragment(MysteryFragment fragment)
    {
        if (!(this.level() instanceof ServerLevel serverLevel))
        {
            return;
        }

        // ArmorStand — «стойка для брони», удобная невидимая табличка с текстом.
        // Ставим её на 2 блока правее (X+2) и на 2 блока дальше (Z+2) от спутника.
        ArmorStand stand = new ArmorStand(serverLevel, this.getX() + 2.0D, this.getY(), this.getZ() + 2.0D);
        stand.setInvisible(true);
        stand.setNoGravity(true);
        stand.setInvulnerable(true);
        stand.setCustomName(Component.literal("§5" + fragment.getLine()));
        stand.setCustomNameVisible(true);
        serverLevel.addFreshEntity(stand);

        // Через 6000 тиков сервер выполнит stand::discard — табличка исчезнет.
        // MinecraftServer.tell(TickTask) — планировщик задач «сделать что-то в такой-то тик».
        MinecraftServer server = serverLevel.getServer();
        server.tell(new TickTask(server.getTickCount() + 6000, stand::discard));
    }

    /**
     * Проверяет условия открытия всех фрагментов и открывает те, что доступны.
     * Вызывается после каждого сбора следов/слухов.
     *
     * @param level серверный мир
     */
    public void tryGrantFragments(ServerLevel level)
    {
        // FRAG_1_ECHO: спутник лично собрал 5 эхо-следов.
        if (directEchoesSeen >= 5)
        {
            grantFragment(MysteryFragment.FRAG_1_ECHO);
        }

        // FRAG_2_MOB: спутник «услышал» слухи от 3 других мобов.
        if (mobRumorsHeard >= 3)
        {
            grantFragment(MysteryFragment.FRAG_2_MOB);
        }

        // FRAG_3_TRUST: доверие падало ниже 30 и потом поднималось выше 70.
        if (hadHighAfterLow)
        {
            grantFragment(MysteryFragment.FRAG_3_TRUST);
        }

        // FRAG_4_TRUTH: прошли игровые сутки с первого тика спутника.
        if (firstSpawnTime > 0 && level.getGameTime() - firstSpawnTime > 24000L)
        {
            grantFragment(MysteryFragment.FRAG_4_TRUTH);
        }
    }

    // ---------------------------------------------------------------------
    // Голод
    // ---------------------------------------------------------------------

    /**
     * @return текущий голод спутника (0..100)
     */
    public int getHunger()
    {
        return hunger;
    }

    /**
     * Кормит спутника: голод растёт (не выше 100).
     * Если спутник помнит недавние убийства животных, одно из них «прощается»
     * (из очереди recentAnimalKills убирается самое старое).
     *
     * @param amount на сколько поднять голод
     */
    public void feed(int amount)
    {
        hunger = Mth.clamp(hunger + amount, 0, 100);
        if (!recentAnimalKills.isEmpty())
        {
            recentAnimalKills.pollFirst();
        }
    }

    // ---------------------------------------------------------------------
    // Уход и возврат
    // ---------------------------------------------------------------------

    /**
     * @return true, если спутник сейчас ушёл
     */
    public boolean isLeaving()
    {
        return leaving;
    }

    /**
     * @return true, если финальный диалог уже запущен
     */
    public boolean isFinalTriggered()
    {
        return finalTriggered;
    }

    /**
     * @return выбор игрока в финале: null, "bond" или "release"
     */
    public String getFinalChoice()
    {
        return finalChoice;
    }

    /**
     * Сбрасывает состояние финала (используется командой /companion recall,
     * чтобы вернуть спутника, даже если его отпустили навсегда).
     */
    public void resetFinalState()
    {
        finalTriggered = false;
        finalChoice = null;
        finalDialogueIndex = 0;
        finalPlaying = false;
        finalPlaybackEnd = 0;
    }

    /**
     * @return true, если прямо сейчас идёт пошаговое проигрывание финальных строк
     */
    public boolean isFinalPlaying()
    {
        return finalPlaying;
    }

    /**
     * @return true, если все финальные строки уже были показаны
     *         (finalDialogueIndex достиг длины FINAL_LINES)
     */
    public boolean hasPlayedFinalLines()
    {
        return finalDialogueIndex >= FINAL_LINES.length;
    }

    /**
     * Возвращает текстовый статус возвращения спутника.
     *
     * @return строка статуса или null, если спутник никуда не уходил
     */
    public String getReturnStatus()
    {
        // Спутник на месте — статуса возврата нет.
        if (!leaving)
        {
            return null;
        }

        // Выбор "release" — спутник ушёл навсегда.
        if (finalChoice != null)
        {
            return "§cУшёл навсегда. Возврат невозможен.";
        }

        if (!(this.level() instanceof ServerLevel level))
        {
            return null;
        }

        long delay = EchoConfig.RETURN_DELAY_DAYS.get() * 24000L;
        long elapsed = level.getGameTime() - leftAtTime;
        long remaining = Math.max(0L, delay - elapsed);

        if (remaining > 0)
        {
            // Осталось дней и минут (1 минута = 1200 тиков, 1 день = 24000 тиков).
            long days = remaining / 24000L;
            long minutes = (remaining % 24000L) / 20L / 60L;
            return "§eВернётся через " + days + " дн. " + minutes + " мин. §7(если не натворишь нового)";
        }

        // Срок вышел. Если у ближайшего игрока свежий негативный слух — спутник ждёт.
        Player nearest = level.getNearestPlayer(this, RETURN_SEARCH_RADIUS);
        if (nearest != null && hasFreshNegativeRumor(nearest))
        {
            return "§eЖдёт, пока ты исправишься.";
        }
        return "§aВернётся со дня на день.";
    }

    /**
     * Спутник уходит: запоминает время и место, меняет настроение,
     * уведомляет игрока, оставляет слух COMPANION_LEFT и телепортируется
     * на 300–500 блоков в случайном направлении.
     *
     * Если уход вызван низким доверием (finalChoice == null) — спутник может вернуться.
     * Если это выбор "release" — уходит навсегда.
     */
    public void startLeaving()
    {
        // Уже ушли — второй раз не уходим.
        if (leaving)
        {
            return;
        }

        if (!(this.level() instanceof ServerLevel level))
        {
            return;
        }

        long gameTime = level.getGameTime();
        leaving = true;
        leftAtTime = gameTime;
        // Ушёл из-за низкого доверия, если финальный выбор ещё не сделан.
        leftByLowTrust = (finalChoice == null);
        setMood(CompanionMood.WITHDRAWN);
        lastLeavePos = blockPosition();

        // Уведомляем ближайшего игрока (в радиусе 32 блоков).
        Player nearest = level.getNearestPlayer(this, 32.0D);
        if (nearest != null)
        {
            if (leftByLowTrust)
            {
                sendQueued(nearest, "<Спутник> Я ухожу. Не ищи меня.");
                sendQueued(nearest,
                        "§7§oЯ вернусь через " + EchoConfig.RETURN_DELAY_DAYS.get()
                                + " игровых дня, если перестанешь делать плохое. "
                                + "Если снова начнёшь — срок начнётся заново.");
            }
            else
            {
                sendQueued(nearest, "<Спутник> Я ухожу. Навсегда.");
                sendQueued(nearest, "§7§oЭто твой выбор. Обратной дороги нет.");
            }
        }

        // Оставляем в мире слух «спутник ушёл» (надёжность 90, видел сам).
        MobRumorStorage.addRumor(this, new Rumor(
                EchoEvent.COMPANION_LEFT,
                UUID.randomUUID(),
                this.getUUID(),
                EntityType.getKey(this.getType()).toString(),
                90,
                true
        ));

        // --- Телепорт на 300–500 блоков в случайном направлении ---
        double angle = level.random.nextDouble() * Math.PI * 2.0D;
        double distance = 300.0D + level.random.nextDouble() * 200.0D; // 300..500
        int targetX = Mth.floor(this.getX() + Math.cos(angle) * distance);
        int targetZ = Mth.floor(this.getZ() + Math.sin(angle) * distance);

        // Находим поверхность в точке телепорта, чтобы не оказаться в земле или в воздухе.
        BlockPos column = new BlockPos(targetX, this.blockPosition().getY(), targetZ);
        BlockPos surface = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column);

        // Принудительно загружаем чанк назначения (как /forceload), чтобы спутник
        // там тикал: иначе в выгруженном чанке он бы «замер» и никогда не вернулся сам,
        // а команды /companion state и /companion recall его бы не нашли.
        level.setChunkForced(surface.getX() >> 4, surface.getZ() >> 4, true);

        // Останавливаем навигацию и телепортируемся.
        this.getNavigation().stop();
        this.teleportTo(surface.getX() + 0.5D, surface.getY(), surface.getZ() + 0.5D);
    }

    /**
     * Возвращает спутника к ближайшему игроку.
     *
     * @param level серверный мир
     */
    public void returnToPlayer(ServerLevel level)
    {
        // Ищем ближайшего игрока (радиус 10000 — фактически весь мир).
        Player nearest = level.getNearestPlayer(this, RETURN_SEARCH_RADIUS);
        if (nearest == null)
        {
            return;
        }

        // Проверяем, сколько спутник отсутствовал (до сброса leftAtTime ниже).
        // 4 игровых дня = 4 * 24000 = 96000 тиков.
        boolean longAbsence = leftAtTime >= 0L
                && level.getGameTime() - leftAtTime > 96000L;

        // Снимаем принудительную загрузку чанка, в котором спутник ждал возвращения.
        if (this.level() == level)
        {
            level.setChunkForced(this.blockPosition().getX() >> 4, this.blockPosition().getZ() >> 4, false);
        }

        // Ищем безопасное место в 20–30 блоках от игрока.
        BlockPos target = findSafePositionNear(level, nearest.blockPosition());

        // Телепортируемся в центр блока.
        this.getNavigation().stop();
        this.teleportTo(target.getX() + 0.5D, target.getY(), target.getZ() + 0.5D);

        // Сбрасываем состояние ухода.
        leaving = false;
        leftAtTime = -1;
        leftByLowTrust = false;
        setMood(CompanionMood.ANXIOUS);
        setTrust(EchoConfig.RETURN_TRUST.get());

        // Сообщения и звук. Если спутник отсутствовал дольше 4 игровых дней,
        // он рассказывает, что видел края мира; иначе просто говорит, что помнит.
        if (longAbsence)
        {
            sendQueued(nearest, "<Спутник> Я вернулся. Я видел края. Там тишина.");
        }
        else
        {
            sendQueued(nearest, "<Спутник> Я вернулся. Но я помню.");
        }
        sendQueued(nearest, "§7§oНадеюсь, ты больше не будешь делать то, что меня расстроило.");
        MoodEffectsHandler.playReturnSound(this);
    }

    /**
     * Ищет безопасную позицию в 20–30 блоках от точки base:
     * сверху воздух, снизу твёрдый блок. Если не нашли — base.offset(5, 0, 5).
     *
     * @param level серверный мир
     * @param base  позиция игрока
     * @return подходящая позиция для появления спутника
     */
    private BlockPos findSafePositionNear(ServerLevel level, BlockPos base)
    {
        for (int attempt = 0; attempt < 16; attempt++)
        {
            // Случайный угол и расстояние 20..30 блоков.
            double angle = level.random.nextDouble() * Math.PI * 2.0D;
            double distance = 20.0D + level.random.nextDouble() * 10.0D;
            int x = base.getX() + Mth.floor(Math.cos(angle) * distance);
            int z = base.getZ() + Mth.floor(Math.sin(angle) * distance);

            // Верхний блок поверхности в этой колонке.
            BlockPos surface = level.getHeightmapPos(
                    Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    new BlockPos(x, base.getY(), z)
            );

            BlockState at = level.getBlockState(surface);
            BlockState below = level.getBlockState(surface.below());

            // В surface — воздух (место для спутника), под ним — твёрдый блок (пол).
            if (at.isAir() && below.isSolid())
            {
                return surface;
            }
        }

        // Не нашли подходящего места — встаём чуть в стороне от игрока.
        return base.offset(5, 0, 5);
    }

    /**
     * Автоматический возврат: вызывается раз в 200 тиков.
     * Возвращает спутника, если срок вышел и у игрока нет свежих негативных слухов.
     * Если негатив есть — срок отсчитывается заново.
     *
     * @param level серверный мир
     */
    public void tryAutoReturn(ServerLevel level)
    {
        // Возвращаться может только тот, кто ушёл из-за низкого доверия и не выбран "навсегда".
        if (!leaving || !leftByLowTrust || leftAtTime < 0 || finalChoice != null)
        {
            return;
        }

        long delay = EchoConfig.RETURN_DELAY_DAYS.get() * 24000L;
        if (level.getGameTime() - leftAtTime < delay)
        {
            return;
        }

        Player nearest = level.getNearestPlayer(this, RETURN_SEARCH_RADIUS);

        // Свежий негативный слух — спутник не возвращается и «начинает срок заново».
        if (nearest != null && hasFreshNegativeRumor(nearest))
        {
            leftAtTime = level.getGameTime();
            return;
        }

        returnToPlayer(level);
    }

    /**
     * Есть ли у спутника свежий (не старше 24000 тиков) неопровергнутый
     * негативный слух об этом игроке?
     *
     * @param player проверяемый игрок
     * @return true, если такой слух есть
     */
    private boolean hasFreshNegativeRumor(Player player)
    {
        for (Rumor rumor : MobRumorStorage.getRumors(this))
        {
            if (rumor.isDenied())
            {
                continue;
            }
            if (rumor.getEvent().getWeight() <= 0)
            {
                continue;
            }
            if (rumor.getAge() > 24000)
            {
                continue;
            }
            if (!Objects.equals(rumor.getPlayerId(), player.getUUID()))
            {
                continue;
            }
            return true;
        }
        return false;
    }

    // ---------------------------------------------------------------------
    // Финал
    // ---------------------------------------------------------------------

    /**
     * Проверяет, можно ли запустить финальный диалог.
     * Нужно: финал ещё не запущен, доверие >= 80, собраны все 4 фрагмента.
     *
     * @param player игрок (оставлен для будущих проверок)
     * @return true, если финал запущен этим вызовом
     */
    public boolean tryTriggerFinal(Player player)
    {
        if (finalTriggered)
        {
            return false;
        }
        if (getTrust() < 80)
        {
            return false;
        }
        // Все ли фрагменты собраны: сравниваем размер набора с числом констант enum.
        if (fragments.size() < MysteryFragment.values().length)
        {
            return false;
        }

        finalTriggered = true;
        finalDialogueIndex = 0;
        finalPlaying = false;
        finalPlaybackEnd = 0;

        // Отмечаем запуск финала в квестовой цепочке (квест Q6).
        if (this.level() instanceof ServerLevel serverLevel)
        {
            ServerPlayer nearestServerPlayer = getNearestServerPlayer(serverLevel, OWNER_RADIUS);
            if (nearestServerPlayer != null)
            {
                QuestManager.markFinalTriggered(nearestServerPlayer);
            }
        }

        return true;
    }

    /**
     * Проигрывает финальный диалог по очереди с задержками через TickTask:
     * 5 реплик спутника (t+0, 35, 70, 105, 140) и 2 подсказки выбора
     * (t+175, t+190). На каждом шаге проверяется, что спутник жив и выбор
     * ещё не сделан. Повторный вызов во время проигрывания не запускает
     * диалог заново, а лишь коротко напоминает вопрос.
     *
     * @param player игрок, которому показываем диалог (ожидается ServerPlayer)
     */
    public void playFinalLines(Player player)
    {
        // Диалог не запущен или выбор уже сделан — ничего не показываем.
        if (!finalTriggered || finalChoice != null)
        {
            return;
        }

        // Цепочку TickTask можно строить только для серверного игрока.
        if (!(player instanceof ServerPlayer serverPlayer))
        {
            return;
        }

        // Все строки уже были показаны ранее — напоминаем, что нужно выбрать.
        if (hasPlayedFinalLines())
        {
            serverPlayer.sendSystemMessage(Component.literal(
                    "§7Сделай выбор: /companion choose bond или /companion choose release"));
            return;
        }

        // Диалог уже проигрывается — не запускаем вторую цепочку параллельно.
        if (finalPlaying)
        {
            serverPlayer.sendSystemMessage(Component.literal("<Спутник> Что ты выберешь?"));
            return;
        }

        if (!(level() instanceof ServerLevel serverLevel))
        {
            return;
        }
        MinecraftServer server = serverLevel.getServer();
        if (server == null)
        {
            return;
        }

        // Запоминаем, что диалог пошёл, и начинаем отсчёт строк с нуля.
        finalPlaying = true;
        finalDialogueIndex = 0;

        int baseTick = server.getTickCount();
        finalPlaybackEnd = baseTick + FINAL_LINE_OFFSETS[FINAL_LINE_OFFSETS.length - 1];

        for (int i = 0; i < FINAL_LINES.length; i++)
        {
            final int lineIndex = i;
            int sendTick = baseTick + FINAL_LINE_OFFSETS[i];

            server.tell(new TickTask(sendTick, () ->
            {
                // Спутник мог умереть/исчезнуть, игрок — сделать выбор или выйти.
                if (!finalTriggered || finalChoice != null
                        || !isAlive() || isRemoved() || serverPlayer.isRemoved())
                {
                    finalPlaying = false;
                    return;
                }

                // sendSystemMessage отправляет строку сразу, минуя ChatQueue,
                // чтобы реплики шли строго в заданном порядке и с нужной задержкой.
                serverPlayer.sendSystemMessage(Component.literal(FINAL_LINES[lineIndex]));
                finalDialogueIndex = lineIndex + 1;

                // После последней (7-й) строки проигрывание окончено.
                if (lineIndex == FINAL_LINES.length - 1)
                {
                    finalPlaying = false;
                }
            }));
        }
    }

    /**
     * Применяет финальный выбор игрока.
     *
     * @param choice "bond" — оставить навсегда, "release" — отпустить
     */
    public void applyFinalChoice(String choice)
    {
        // Принимаем только два допустимых значения.
        if (!"bond".equals(choice) && !"release".equals(choice))
        {
            return;
        }

        finalChoice = choice;

        // Выбор сделан — останавливаем пошаговое проигрывание и напоминания.
        finalPlaying = false;
        finalPlaybackEnd = 0;

        // Запоминаем ближайшего серверного игрока ДО возможного ухода:
        // при "release" спутник телепортируется за 300–500 блоков, и искать
        // игрока рядом с ним будет уже поздно.
        ServerPlayer questPlayer = null;
        if (this.level() instanceof ServerLevel serverLevel)
        {
            questPlayer = getNearestServerPlayer(serverLevel, OWNER_RADIUS);
        }

        if ("bond".equals(choice))
        {
            // Игрок выбрал остаться: спутник счастлив, доверие максимальное
            // (напрямую через setTrust, чтобы финал не упирался в дневной лимит).
            setMood(CompanionMood.HAPPY);
            setTrust(100);
            notifyNearestImmediate("<Спутник> Тогда я останусь. И мы запишем это вместе.");
        }
        else
        {
            // Игрок выбрал отпустить: спутник уходит навсегда.
            setMood(CompanionMood.WITHDRAWN);
            notifyNearestImmediate("<Спутник> Теперь ты — эхо.");
            startLeaving();
        }

        // Отмечаем финальный выбор в квестовой цепочке (квест Q7).
        if (questPlayer != null)
        {
            QuestManager.markChoiceMade(questPlayer);
        }
    }

    /**
     * @return игровое время (в тиках) последнего ПКМ по спутнику
     */
    public long getLastInteractTime()
    {
        return lastInteractTime;
    }

    /**
     * @param gameTime игровое время (в тиках) последнего ПКМ по спутнику
     */
    public void setLastInteractTime(long gameTime)
    {
        this.lastInteractTime = gameTime;
    }

    /**
     * Попытка «опровергнуть» слух: игрок убеждает спутника, что самый весомый
     * негативный слух о нём — неправда.
     *
     * Шанс успеха = 30 + trust / 2 (в процентах).
     * Успех: худший слух помечается denied, доверие +2 (через дневной лимит addTrustCapped).
     * Провал: доверие -3, настроение ANXIOUS.
     * Если негативных слухов нет — ничего не меняем и возвращаем 0.
     *
     * Кулдаун здесь больше НЕ проверяется: общий кулдаун на все ПКМ по спутнику
     * (включая Shift+ПКМ) находится в PlayerActionHandler и использует
     * EchoConfig.COMPANION_INTERACT_COOLDOWN_TICKS.
     *
     * @param player игрок, который оправдывается
     * @return 0 — негативных слухов нет, 1 — успех, -1 — провал
     */
    public int attemptDeny(Player player)
    {
        // Берём список слухов (это копии, прочитанные из NBT),
        // ищем худший неопровергнутый негативный слух этого игрока
        // и потом при необходимости записываем список обратно через setRumors.
        List<Rumor> rumors = MobRumorStorage.getRumors(this);
        Rumor worst = null;

        for (Rumor rumor : rumors)
        {
            if (rumor.isDenied())
            {
                continue;
            }
            if (rumor.getEvent().getWeight() <= 0)
            {
                continue;
            }
            if (!Objects.equals(rumor.getPlayerId(), player.getUUID()))
            {
                continue;
            }
            // «Худший» — с максимальной надёжностью.
            if (worst == null || rumor.getReliability() > worst.getReliability())
            {
                worst = rumor;
            }
        }

        // Негативных слухов об игроке нет — опровергать нечего,
        // доверие и настроение не трогаем.
        if (worst == null)
        {
            return 0;
        }

        int chance = 30 + getTrust() / 2;

        if (getRandom().nextInt(100) < chance)
        {
            // Успех: слух признан ложным и больше не учитывается.
            worst.setDenied(true);
            MobRumorStorage.setRumors(this, rumors);
            addTrustCapped(2);
            return 1;
        }

        // Провал: спутник ещё и обижается.
        addTrust(-3);
        setMood(CompanionMood.ANXIOUS);
        return -1;
    }

    // ---------------------------------------------------------------------
    // Настроение и доверие (синхронизируемые данные)
    // ---------------------------------------------------------------------

    /**
     * @return текущее настроение спутника
     */
    public CompanionMood getMood()
    {
        return CompanionMood.fromOrdinal(this.entityData.get(DATA_MOOD));
    }

    /**
     * @param mood новое настроение (null заменяется на CALM)
     */
    public void setMood(CompanionMood mood)
    {
        CompanionMood newMood = mood == null ? CompanionMood.CALM : mood;
        CompanionMood oldMood = getMood();

        this.entityData.set(DATA_MOOD, newMood.ordinal());

        // Если настроение действительно изменилось — играем звук (только на сервере).
        if (oldMood != newMood && !this.level().isClientSide())
        {
            MoodEffectsHandler.playMoodSound(this);
        }
    }

    /**
     * @return текущее доверие (0..100)
     */
    public int getTrust()
    {
        return this.entityData.get(DATA_TRUST);
    }

    /**
     * @param trust новое доверие (ограничивается диапазоном 0..100)
     */
    public void setTrust(int trust)
    {
        this.entityData.set(DATA_TRUST, Mth.clamp(trust, 0, MAX_TRUST));
    }

    /**
     * Изменяет доверие на указанную величину (может быть отрицательной).
     *
     * @param delta прибавка к доверию
     */
    public void addTrust(int delta)
    {
        setTrust(getTrust() + delta);
    }

    /**
     * @return игровое время последней прибавки доверия за разговор (-99999 — ещё не было)
     */
    public long getLastTalkTrustTime()
    {
        return lastTalkTrustTime;
    }

    /**
     * @param time игровое время последней прибавки доверия за разговор
     */
    public void setLastTalkTrustTime(long time)
    {
        this.lastTalkTrustTime = time;
    }

    /**
     * @return игровое время последней прибавки доверия за кормление (-99999 — ещё не было)
     */
    public long getLastFeedTrustTime()
    {
        return lastFeedTrustTime;
    }

    /**
     * @param time игровое время последней прибавки доверия за кормление
     */
    public void setLastFeedTrustTime(long time)
    {
        this.lastFeedTrustTime = time;
    }

    /**
     * Есть ли у спутника непроверенный (не опровергнутый) свежий негативный слух
     * об указанном игроке. Такой слух не даёт доверию подняться выше
     * negativeRumorTrustCap, пока игрок не опровергнет его (Shift+ПКМ).
     *
     * @param playerId UUID проверяемого игрока
     * @return true, если есть хотя бы один такой слух
     */
    public boolean hasUndeniedNegativeRumor(UUID playerId)
    {
        if (playerId == null)
        {
            return false;
        }

        for (Rumor rumor : MobRumorStorage.getRumors(this))
        {
            if (rumor.getEvent().getWeight() <= 0)
            {
                continue;
            }
            if (!playerId.equals(rumor.getPlayerId()))
            {
                continue;
            }
            if (rumor.isDenied())
            {
                continue;
            }
            // Слух старше суток (24000 тиков) уже не считается свежим.
            if (rumor.getAge() > 24000)
            {
                continue;
            }
            return true;
        }
        return false;
    }

    /**
     * UUID ближайшего к спутнику игрока (в радиусе 32 блоков) или null, если игрока рядом нет.
     *
     * @return UUID ближайшего игрока или null
     */
    private UUID getClosestPlayerId()
    {
        Player nearest = this.level().getNearestPlayer(this, OWNER_RADIUS);
        return nearest != null ? nearest.getUUID() : null;
    }

    /**
     * Прибавляет доверие с учётом ограничителей:
     *  - за один игровой день можно набрать не больше dailyTrustCap;
     *  - пока у спутника есть негативный слух об игроке, доверие не поднимается
     *    выше negativeRumorTrustCap.
     * Отрицательная прибавка применяется как обычно (через addTrust).
     *
     * @param delta желаемая прибавка (может быть отрицательной)
     * @return сколько доверия реально добавилось (для delta < 0 — само delta)
     */
    public int addTrustCapped(int delta)
    {
        if (delta < 0)
        {
            addTrust(delta);
            return delta;
        }

        if (delta == 0)
        {
            return 0;
        }

        // Дневной лимит считается по игровому времени серверного мира.
        if (!(this.level() instanceof ServerLevel level))
        {
            return 0;
        }

        long day = level.getGameTime() / 24000L;

        // Начался новый игровой день — сбрасываем дневной счётчик и флаг уведомления.
        if (day != lastTrustResetDay)
        {
            lastTrustResetDay = day;
            trustGainedToday = 0;
            negativeCapNotified = false;
        }

        int dailyCap = EchoConfig.DAILY_TRUST_CAP.get();

        // Дневной лимит уже выбран — доверие не растёт.
        if (trustGainedToday >= dailyCap)
        {
            return 0;
        }

        // Сколько из запрошенной прибавки можно дать с учётом дневного лимита.
        int allowed = Math.min(delta, dailyCap - trustGainedToday);

        int oldTrust = getTrust();
        int newTrust = oldTrust + allowed;
        UUID pid = getClosestPlayerId();
        int negativeCap = EchoConfig.NEGATIVE_RUMOR_TRUST_CAP.get();

        // Если у ближайшего игрока есть непроверенный негативный слух —
        // доверие упирается в потолок и рост «сгорает».
        if (pid != null && hasUndeniedNegativeRumor(pid) && newTrust > negativeCap)
        {
            newTrust = negativeCap;

            // Один раз за игровой день сообщаем игроку причину.
            // getNearestPlayer(сущность, радиус) возвращает Player или null,
            // поэтому проверяем на null, а не через instanceof.
            if (!negativeCapNotified)
            {
                Player nearby = level.getNearestPlayer(this, 16.0D);
                if (nearby != null)
                {
                    negativeCapNotified = true;
                    sendQueued(nearby, "<Спутник> Пока я помню плохое — больше доверять не смогу.");
                }
            }
        }

        // setTrust сам ограничивает значение диапазоном 0..100.
        setTrust(newTrust);

        // Фактически добавленное доверие (после потолка и клампа 100).
        int actual = Math.max(0, getTrust() - oldTrust);
        trustGainedToday += actual;
        return actual;
    }

    // ---------------------------------------------------------------------
    // Сохранение в NBT (переживает перезапуск мира)
    // ---------------------------------------------------------------------

    /**
     * Дописывает наши поля в NBT сущности при сохранении мира.
     * Синхронизируемые данные сами по себе на диск не сохраняются,
     * поэтому всё состояние пишем вручную.
     *
     * @param tag тег сущности
     */
    @Override
    public void addAdditionalSaveData(CompoundTag tag)
    {
        super.addAdditionalSaveData(tag);

        // Настроение и доверие.
        tag.putInt("CompanionMood", getMood().ordinal());
        tag.putInt("CompanionTrust", getTrust());

        // Фрагменты тайны: список строк-имён констант enum (FRAG_1_ECHO и т.д.).
        ListTag fragmentList = new ListTag();
        for (MysteryFragment fragment : fragments)
        {
            fragmentList.add(StringTag.valueOf(fragment.name()));
        }
        tag.put("Fragments", fragmentList);

        // Голод и серия убийств.
        tag.putInt("Hunger", hunger);
        tag.putLong("LastHungerTick", lastHungerTick);

        // Счётчики для фрагментов.
        tag.putInt("DirectEchoesSeen", directEchoesSeen);
        tag.putInt("MobRumorsHeard", mobRumorsHeard);
        tag.putBoolean("HadLowTrust", hadLowTrust);
        tag.putBoolean("HadHighAfterLow", hadHighAfterLow);
        tag.putLong("FirstSpawnTime", firstSpawnTime);

        // Финал.
        tag.putBoolean("FinalTriggered", finalTriggered);
        // Строку с null в NBT не положить — пишем пустую строку, а при чтении превращаем обратно в null.
        tag.putString("FinalChoice", finalChoice != null ? finalChoice : "");
        tag.putInt("FinalDialogueIndex", finalDialogueIndex);

        // Уход и возврат.
        tag.putBoolean("Leaving", leaving);
        tag.putLong("LeftAtTime", leftAtTime);
        tag.putBoolean("LeftByLowTrust", leftByLowTrust);
        if (lastLeavePos != null)
        {
            // BlockPos -> одно long-число (как в EchoTrail).
            tag.putLong("LastLeavePos", lastLeavePos.asLong());
        }

        // Ограничители роста доверия.
        tag.putLong("LastTalkTrustTime", lastTalkTrustTime);
        tag.putLong("LastFeedTrustTime", lastFeedTrustTime);
        tag.putInt("TrustGainedToday", trustGainedToday);
        tag.putLong("LastTrustResetDay", lastTrustResetDay);
        tag.putBoolean("NegativeCapNotified", negativeCapNotified);
    }

    /**
     * Читает наши поля из NBT при загрузке сущности.
     *
     * @param tag тег сущности
     */
    @Override
    public void readAdditionalSaveData(CompoundTag tag)
    {
        super.readAdditionalSaveData(tag);

        if (tag.contains("CompanionMood"))
        {
            // При загрузке пишем настроение напрямую в entityData, а не через setMood,
            // чтобы не играть звук смены настроения каждый раз при загрузке чанка.
            this.entityData.set(DATA_MOOD, CompanionMood.fromOrdinal(tag.getInt("CompanionMood")).ordinal());
        }
        if (tag.contains("CompanionTrust"))
        {
            setTrust(tag.getInt("CompanionTrust"));
        }

        // Фрагменты: пустой набор, затем читаем строки имён.
        fragments.clear();
        ListTag fragmentList = tag.getList("Fragments", Tag.TAG_STRING);
        for (int i = 0; i < fragmentList.size(); i++)
        {
            // valueOf бросает исключение на неизвестном имени — защищаемся try/catch,
            // чтобы сохранение от другой версии мода не ломало загрузку мира.
            try
            {
                fragments.add(MysteryFragment.valueOf(fragmentList.getString(i)));
            }
            catch (IllegalArgumentException ignored)
            {
                // Неизвестный фрагмент просто пропускаем.
            }
        }

        // Голод: ключ в NBT называется "Hunger". Если его нет (совсем старое
        // сохранение), ставим стартовые 70, чтобы не получить случайный 0.
        // На всякий случай поддерживаем и ключ "hunger" в нижнем регистре.
        if (tag.contains("Hunger"))
        {
            hunger = Mth.clamp(tag.getInt("Hunger"), 0, 100);
        }
        else if (tag.contains("hunger"))
        {
            hunger = Mth.clamp(tag.getInt("hunger"), 0, 100);
        }
        else
        {
            hunger = 70;
        }
        lastHungerTick = tag.getLong("LastHungerTick");

        directEchoesSeen = tag.getInt("DirectEchoesSeen");
        mobRumorsHeard = tag.getInt("MobRumorsHeard");
        hadLowTrust = tag.getBoolean("HadLowTrust");
        hadHighAfterLow = tag.getBoolean("HadHighAfterLow");
        // Если ключа нет (старое сохранение) — -1, и в первом же тике время инициализируется.
        firstSpawnTime = tag.contains("FirstSpawnTime") ? tag.getLong("FirstSpawnTime") : -1L;

        finalTriggered = tag.getBoolean("FinalTriggered");
        String storedChoice = tag.getString("FinalChoice");
        finalChoice = storedChoice.isEmpty() ? null : storedChoice;
        finalDialogueIndex = Math.min(tag.getInt("FinalDialogueIndex"), FINAL_LINES.length);
        // Пошаговое проигрывание — runtime-состояние: после загрузки мира
        // старые задачи TickTask уже не выполнятся, поэтому сбрасываем флаги.
        finalPlaying = false;
        finalPlaybackEnd = 0;

        leaving = tag.getBoolean("Leaving");
        leftAtTime = tag.contains("LeftAtTime") ? tag.getLong("LeftAtTime") : -1L;
        leftByLowTrust = tag.getBoolean("LeftByLowTrust");
        lastLeavePos = tag.contains("LastLeavePos")
                ? BlockPos.of(tag.getLong("LastLeavePos"))
                : null;

        // Ограничители роста доверия (если ключей нет — значения по умолчанию).
        lastTalkTrustTime = tag.contains("LastTalkTrustTime") ? tag.getLong("LastTalkTrustTime") : -99999L;
        lastFeedTrustTime = tag.contains("LastFeedTrustTime") ? tag.getLong("LastFeedTrustTime") : -99999L;
        trustGainedToday = tag.getInt("TrustGainedToday");
        lastTrustResetDay = tag.contains("LastTrustResetDay") ? tag.getLong("LastTrustResetDay") : -1L;
        negativeCapNotified = tag.getBoolean("NegativeCapNotified");
    }

    /**
     * Цель «идти за ближайшим игроком».
     *
     * Внутренний static-класс-наследник Goal.
     * Minecraft сам вызывает canUse()/canContinueToUse()/tick()/stop():
     *   - canUse() решает, стоит ли начинать идти;
     *   - canContinueToUse() — продолжать ли;
     *   - tick() — что делать каждый тик, пока цель активна;
     *   - stop() — уборка после завершения.
     */
    static class FollowPlayerGoal extends Goal
    {
        /** Радиус поиска игрока. */
        private static final double SEARCH_RADIUS = 32.0D;

        /** Дистанция (в блоках), ближе которой спутник перестаёт подходить. */
        private static final double STOP_DISTANCE = 3.0D;

        /** Шанс «пропустить» ход, когда спутник обижен (60%). */
        private static final float OFFENDED_SKIP_CHANCE = 0.6F;

        private final CompanionEntity companion;

        /** Множитель скорости ходьбы (1.0 = обычная скорость из атрибутов). */
        private final double speedModifier;

        /** Игрок, за которым идём сейчас. */
        private Player target;

        FollowPlayerGoal(CompanionEntity companion, double speedModifier)
        {
            this.companion = companion;
            this.speedModifier = speedModifier;
        }

        /**
         * Можно ли начать идти за игроком.
         * Вызывается Minecraft регулярно, пока цель не активна.
         */
        @Override
        public boolean canUse()
        {
            // Замкнутый спутник ни за кем не ходит.
            if (companion.getMood() == CompanionMood.WITHDRAWN)
            {
                return false;
            }

            // Отпущенный навсегда спутник тоже не ходит за игроком.
            if ("release".equals(companion.finalChoice))
            {
                return false;
            }

            // Ищем ближайшего игрока в радиусе 32 блоков.
            Player nearest = companion.level().getNearestPlayer(companion, SEARCH_RADIUS);
            if (nearest == null)
            {
                return false;
            }

            // Обиженный спутник с шансом 60% пропускает попытку пойти.
            if (companion.getMood() == CompanionMood.OFFENDED
                    && companion.getRandom().nextFloat() < OFFENDED_SKIP_CHANCE)
            {
                return false;
            }

            this.target = nearest;
            return true;
        }

        /**
         * Продолжать ли движение. Вызывается каждый тик, пока цель активна.
         */
        @Override
        public boolean canContinueToUse()
        {
            if (companion.getMood() == CompanionMood.WITHDRAWN || "release".equals(companion.finalChoice))
            {
                return false;
            }
            if (target == null || !target.isAlive())
            {
                return false;
            }
            // Игрок убежал слишком далеко — бросаем погоню
            // (в следующий раз canUse найдёт его, если он снова в радиусе 32).
            return companion.distanceToSqr(target) <= SEARCH_RADIUS * SEARCH_RADIUS;
        }

        /**
         * Что делать каждый тик, пока цель активна.
         */
        @Override
        public void tick()
        {
            if (target == null)
            {
                return;
            }

            double distanceSqr = companion.distanceToSqr(target);

            if (distanceSqr > STOP_DISTANCE * STOP_DISTANCE)
            {
                // Далеко — идём к игроку (moveTo прокладывает путь через навигацию).
                companion.getNavigation().moveTo(target, speedModifier);
            }
            else
            {
                // Подошли достаточно близко — останавливаемся и смотрим на игрока.
                companion.getNavigation().stop();
                companion.getLookControl().setLookAt(target, 10.0F, companion.getMaxHeadXRot());
            }
        }

        /**
         * Уборка после завершения цели.
         */
        @Override
        public void stop()
        {
            this.target = null;
            companion.getNavigation().stop();
        }

        /**
         * Просим Minecraft вызывать tick() каждый тик, а не раз в несколько тиков,
         * чтобы движение и поворот были плавными.
         */
        @Override
        public boolean requiresUpdateEveryTick()
        {
            return true;
        }
    }
}
