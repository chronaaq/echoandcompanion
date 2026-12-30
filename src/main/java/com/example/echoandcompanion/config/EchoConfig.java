package com.example.echoandcompanion.config;

import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.config.ModConfig;

/**
 * Конфигурация мода «Слухи».
 *
 * ForgeConfigSpec — штатный способ Forge хранить настройки мода в файле
 * (config/echoandcompanion-common.toml). Значения читаются через .get()
 * у соответствующих IntValue.
 *
 * Тип COMMON — настройки, общие для клиента и сервера (их читает и логика мира).
 */
public final class EchoConfig
{
    /** Сам спецификация конфига (собирается один раз в статическом блоке ниже). */
    public static final ForgeConfigSpec SPEC;

    // ---- Секция companion: настройки спутника ----

    /** Как часто (в тиках) спутник теряет 1 единицу голода. 1200 тиков = 1 минута. */
    public static final ForgeConfigSpec.IntValue HUNGER_INTERVAL;

    /** Порог доверия, ниже которого начинается отсчёт до ухода спутника. */
    public static final ForgeConfigSpec.IntValue LEAVE_THRESHOLD;

    /** Сколько тиков доверие должно держаться ниже порога, прежде чем спутник уйдёт. */
    public static final ForgeConfigSpec.IntValue LEAVE_TICKS;

    /** Через сколько игровых дней (1 день = 24000 тиков) спутник может вернуться. */
    public static final ForgeConfigSpec.IntValue RETURN_DELAY_DAYS;

    /** С каким доверием спутник возвращается. */
    public static final ForgeConfigSpec.IntValue RETURN_TRUST;

    /** Через сколько игровых дней слухи начинают забываться. */
    public static final ForgeConfigSpec.IntValue RUMOR_DECAY_DAYS;

    /** Максимальный возраст слуха (в тиках): старше — забывается полностью. 240000 = 10 дней. */
    public static final ForgeConfigSpec.IntValue RUMOR_MAX_AGE;

    /** Сколько убийств животных за 5 минут спутник считает перебором. */
    public static final ForgeConfigSpec.IntValue OVERKILL_THRESHOLD;

    /** Пауза (в тиках) между прибавками доверия за обычный разговор. 6000 тиков = 5 минут. */
    public static final ForgeConfigSpec.IntValue TALK_TRUST_COOLDOWN;

    /** Пауза (в тиках) между прибавками доверия за кормление. 2400 тиков = 2 минуты. */
    public static final ForgeConfigSpec.IntValue FEED_TRUST_COOLDOWN;

    /** Максимум доверия, который можно набрать за один игровой день (24000 тиков). */
    public static final ForgeConfigSpec.IntValue DAILY_TRUST_CAP;

    /** Потолок доверия, пока у спутника есть непроверенный негативный слух. */
    public static final ForgeConfigSpec.IntValue NEGATIVE_RUMOR_TRUST_CAP;

    /** Голод, начиная с которого спутник сыт и не принимает еду. */
    public static final ForgeConfigSpec.IntValue FEED_MIN_HUNGER;

    /** Задержка в тиках перед первым сообщением в чате при входе игрока в мир. */
    public static final ForgeConfigSpec.IntValue INITIAL_MESSAGE_DELAY_TICKS;

    /** Кулдаун в тиках между любыми ПКМ по спутнику (взаимодействиями). */
    public static final ForgeConfigSpec.IntValue COMPANION_INTERACT_COOLDOWN_TICKS;

    // ---- Секция notes: настройки записок в мире ----

    /** Раз в сколько игровых дней мод пытается заспавнить записку. */
    public static final ForgeConfigSpec.IntValue NOTE_INTERVAL_DAYS;

    /** Шанс спавна записки в день попытки (в процентах). */
    public static final ForgeConfigSpec.IntValue NOTE_CHANCE;

    /** Радиус от игрока, в котором ищется место для записки (в блоках). */
    public static final ForgeConfigSpec.IntValue NOTE_RADIUS;

    // ---- Секция dreams: настройки снов ----

    /** Минимум игровых ночей между снами (по умолчанию 1 — почти каждую ночь). */
    public static final ForgeConfigSpec.IntValue DREAM_MIN_NIGHTS;

    /** Шанс увидеть сон после пробуждения рядом со спутником (в процентах). */
    public static final ForgeConfigSpec.IntValue DREAM_CHANCE;

    /** Длительность сцены сна в тиках (120 тиков = 6 секунд). */
    public static final ForgeConfigSpec.IntValue DREAM_DURATION_TICKS;

    /** Запасной кулдаун в ночах (используется вместе с DREAM_MIN_NIGHTS). */
    public static final ForgeConfigSpec.IntValue DREAM_COOLDOWN_NIGHTS;

    static
    {
        // Builder собирает описание конфига: секции, комментарии, значения по умолчанию и границы.
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();

        // push("companion") открывает секцию [companion] в toml-файле;
        // парный pop() в конце её закрывает.
        builder.comment("Настройки спутника").push("companion");

        HUNGER_INTERVAL = builder
                .comment("Как часто спутник теряет 1 голод (в тиках). 1200 тиков = 1 минута.")
                .defineInRange("hungerInterval", 1200, 200, 24000);

        LEAVE_THRESHOLD = builder
                .comment("Порог доверия, ниже которого спутник может уйти.")
                .defineInRange("leaveThreshold", 15, 0, 100);

        LEAVE_TICKS = builder
                .comment("Сколько тиков доверие должно продержаться ниже порога, прежде чем спутник уйдёт.")
                .defineInRange("leaveTicks", 300, 20, 12000);

        RETURN_DELAY_DAYS = builder
                .comment("Через сколько игровых дней спутник может вернуться после ухода.")
                .defineInRange("returnDelayDays", 2, 1, 30);

        RETURN_TRUST = builder
                .comment("С каким доверием спутник возвращается.")
                .defineInRange("returnTrust", 25, 0, 100);

        RUMOR_DECAY_DAYS = builder
                .comment("Через сколько игровых дней старые слухи начинают забываться.")
                .defineInRange("rumorDecayDays", 3, 1, 30);

        RUMOR_MAX_AGE = builder
                .comment("Максимальный возраст слуха в тиках (24000 = 1 игровой день). Старше — забывается полностью. По умолчанию 240000 = 10 дней.")
                .defineInRange("rumorMaxAge", 240000, 24000, 2400000);

        OVERKILL_THRESHOLD = builder
                .comment("Сколько убийств животных за 5 минут (6000 тиков) спутник считает перебором.")
                .defineInRange("overkillThreshold", 5, 1, 20);

        TALK_TRUST_COOLDOWN = builder
                .comment("Пауза (в тиках) между прибавками доверия за обычный разговор. 6000 тиков = 5 минут.")
                .defineInRange("talkTrustCooldown", 6000, 200, 24000);

        FEED_TRUST_COOLDOWN = builder
                .comment("Пауза (в тиках) между прибавками доверия за кормление. 2400 тиков = 2 минуты.")
                .defineInRange("feedTrustCooldown", 2400, 200, 24000);

        DAILY_TRUST_CAP = builder
                .comment("Максимум доверия, который можно набрать за один игровой день.")
                .defineInRange("dailyTrustCap", 10, 1, 50);

        NEGATIVE_RUMOR_TRUST_CAP = builder
                .comment("Потолок доверия, пока у спутника есть непроверенный негативный слух об игроке.")
                .defineInRange("negativeRumorTrustCap", 60, 0, 100);

        FEED_MIN_HUNGER = builder
                .comment("Голод (0..100), начиная с которого спутник считается сытым и не принимает еду.")
                .defineInRange("feedMinHunger", 85, 0, 100);

        INITIAL_MESSAGE_DELAY_TICKS = builder
                .comment("Задержка в тиках перед первым сообщением при входе в мир (20 тиков = 1 сек)")
                .defineInRange("initialMessageDelayTicks", 100, 0, 1200);

        COMPANION_INTERACT_COOLDOWN_TICKS = builder
                .comment("Кулдаун в тиках между ПКМ по спутнику (20 = 1 сек)")
                .defineInRange("companionInteractCooldownTicks", 10, 0, 200);

        builder.pop();

        // Новая секция [notes] — записки в мире.
        builder.comment("Настройки записок в мире").push("notes");

        NOTE_INTERVAL_DAYS = builder
                .comment("Раз в сколько игровых дней пытаться заспавнить записку.")
                .defineInRange("noteIntervalDays", 1, 1, 30);

        NOTE_CHANCE = builder
                .comment("Шанс спавна записки в день попытки (в процентах).")
                .defineInRange("noteChance", 25, 0, 100);

        NOTE_RADIUS = builder
                .comment("Радиус от игрока (в блоках), в котором ищется место для записки.")
                .defineInRange("noteRadius", 16, 5, 40);

        builder.pop();

        // Новая секция [dreams] — сны при пробуждении рядом со спутником.
        builder.comment("Настройки снов").push("dreams");

        DREAM_MIN_NIGHTS = builder
                .comment("Минимум игровых ночей между снами (1 ночь = 12000 тиков; 1 — почти каждую ночь).")
                .defineInRange("dreamMinNights", 1, 1, 10);

        DREAM_CHANCE = builder
                .comment("Шанс увидеть сон после пробуждения рядом со спутником (в процентах).")
                .defineInRange("dreamChance", 75, 0, 100);

        DREAM_DURATION_TICKS = builder
                .comment("Длительность сцены сна в тиках (120 тиков = 6 секунд).")
                .defineInRange("dreamDurationTicks", 120, 60, 400);

        DREAM_COOLDOWN_NIGHTS = builder
                .comment("Запасной кулдаун в ночах (берётся большее из него и dreamMinNights).")
                .defineInRange("dreamCooldownNights", 1, 1, 10);

        builder.pop();

        // build() фиксирует структуру и возвращает готовую спецификацию.
        SPEC = builder.build();
    }

    /**
     * Утилитарный класс: только статические поля и методы.
     */
    private EchoConfig()
    {
    }

    /**
     * Регистрирует конфиг в Forge.
     * Вызывается один раз в самом начале конструктора {@code EchoAndCompanion}.
     */
    public static void register()
    {
        // ModLoadingContext — контекст загрузки мода; registerConfig связывает
        // наш SPEC с типом COMMON. Forge сам создаст toml-файл и прочитает значения.
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, SPEC);
    }
}
