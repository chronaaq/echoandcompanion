package com.example.echoandcompanion.command;

import com.example.echoandcompanion.config.EchoConfig;
import com.example.echoandcompanion.core.MysteryFragment;
import com.example.echoandcompanion.core.PlayerEchoKnowledge;
import com.example.echoandcompanion.core.Quest;
import com.example.echoandcompanion.core.QuestManager;
import com.example.echoandcompanion.entity.CompanionEntity;
import com.example.echoandcompanion.entity.CompanionMood;
import com.example.echoandcompanion.event.DreamSleepHandler;
import com.example.echoandcompanion.registry.ModEntities;
import com.example.echoandcompanion.rumor.MobRumorStorage;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.List;

/**
 * Отладочная команда /companion (только для операторов, уровень прав 2).
 *
 * Умеет:
 *   /companion state                    — состояние спутников (настроение, доверие, позиция, статус возврата);
 *   /companion help                     — список всех команд мода;
 *   /companion fragments                — какие фрагменты тайны открыты;
 *   /companion forcefrag <name>         — выдать фрагмент по имени (например, FRAG_1_ECHO);
 *   /companion forcefinal               — выставить доверие 100 и выдать все 4 фрагмента (подготовка финала);
 *   /companion choose <bond|release>    — сделать финальный выбор;
 *   /companion recall                   — вернуть ушедшего спутника (или создать заново, если его нет);
 *   /companion dream                    — принудительно запустить сон (тест);
 *   /companion clear                    — очистить подслушанное игроком (ключ "echo_knowledge").
 */
public final class CompanionCommand
{
    /** Строки справки для /companion help. */
    private static final String[] HELP_LINES = {
            "/companion state — состояние спутника",
            "/companion help — этот список",
            "/companion fragments — фрагменты тайны",
            "/companion forcefrag <name> — выдать фрагмент тайны",
            "/companion forcefinal — выдать все фрагменты и доверие 100",
            "/companion choose <bond|release> — финальный выбор",
            "/companion recall — вернуть спутника",
            "/companion dream — запустить сон (тест)",
            "/companion clear — очистить подслушанное",
            "/companion quest — текущая цель",
            "/echo trail — все эхо-следы",
            "/echo inspect <моб> — слухи моба"
    };

    /**
     * Утилитарный класс: запрещаем создавать экземпляры.
     */
    private CompanionCommand()
    {
    }

    /**
     * Регистрирует команду /companion в диспетчере команд.
     *
     * @param dispatcher диспетчер команд Minecraft (Brigadier)
     */
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher)
    {
        dispatcher.register(
                Commands.literal("companion")
                        // Только для операторов (уровень прав 2).
                        .requires(source -> source.hasPermission(2))
                        // /companion state
                        .then(Commands.literal("state")
                                .executes(context -> showState(context.getSource())))
                        // /companion help
                        .then(Commands.literal("help")
                                .executes(context -> showHelp(context.getSource())))
                        // /companion fragments
                        .then(Commands.literal("fragments")
                                .executes(context -> showFragments(context.getSource())))
                        // /companion forcefrag <name>
                        .then(Commands.literal("forcefrag")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .executes(context -> forceFragment(
                                                context.getSource(),
                                                StringArgumentType.getString(context, "name")))))
                        // /companion forcefinal
                        .then(Commands.literal("forcefinal")
                                .executes(context -> forceFinal(context.getSource())))
                        // /companion choose <choice>
                        .then(Commands.literal("choose")
                                .then(Commands.argument("choice", StringArgumentType.word())
                                        .executes(context -> choose(
                                                context.getSource(),
                                                StringArgumentType.getString(context, "choice")))))
                        // /companion recall
                        .then(Commands.literal("recall")
                                .executes(context -> recall(context.getSource())))
                        // /companion dream
                        .then(Commands.literal("dream")
                                .executes(context -> forceDream(context.getSource())))
                        // /companion clear
                        .then(Commands.literal("clear")
                                .executes(context -> clearEavesdropped(context.getSource())))
                        // /companion quest
                        .then(Commands.literal("quest")
                                .executes(context -> showQuest(context.getSource())))
        );
    }

    /**
     * Помощник: все спутники в измерении, из которого выполнена команда.
     *
     * @param level серверный мир (измерение)
     * @return список спутников (может быть пустым)
     */
    private static List<? extends CompanionEntity> findCompanions(ServerLevel level)
    {
        // getEntities(EntityType, Predicate): e -> true — фильтр «подходит любой».
        // List<? extends CompanionEntity> — так объявлен результат в Minecraft 1.20.1.
        return level.getEntities(ModEntities.COMPANION.get(), e -> true);
    }

    /**
     * Выполняет /companion state: состояние каждого спутника в текущем измерении.
     *
     * @param source источник команды
     * @return количество спутников
     */
    private static int showState(CommandSourceStack source)
    {
        ServerLevel level = source.getLevel();
        List<? extends CompanionEntity> list = findCompanions(level);

        // Игрок, выполняющий команду: для него показываем состояние сна
        // (флаг dream_in_progress и время последнего сна в тиках gameTime).
        ServerPlayer statePlayer = source.getPlayer();

        if (list.isEmpty())
        {
            String text = "Спутника нет в мире" + dreamStateSuffix(statePlayer);
            source.sendSuccess(() -> Component.literal(text), false);
            return 0;
        }

        for (CompanionEntity companion : list)
        {
            // toShortString() у BlockPos даёт строку вида "X, Y, Z".
            StringBuilder line = new StringBuilder();
            line.append("mood=").append(companion.getMood())
                    .append(" trust=").append(companion.getTrust())
                    .append(" hunger=").append(companion.getHunger())
                    // Количество слухов в памяти спутника (ключ "echo_rumors" в его persistent data).
                    .append(" rumors=").append(MobRumorStorage.getRumors(companion).size())
                    .append(" pos=").append(companion.blockPosition().toShortString());

            // Если спутник ушёл — добавляем статус возврата.
            String status = companion.getReturnStatus();
            if (status != null)
            {
                line.append(" status=").append(status);
            }

            // Состояние сна игрока: dream=... last_dream_time=...
            line.append(dreamStateSuffix(statePlayer));

            String text = line.toString();
            source.sendSuccess(() -> Component.literal(text), false);
        }

        return list.size();
    }

    /**
     * Возвращает хвост строки для /companion state с состоянием сна игрока:
     * " dream=<true|false> last_dream_time=<тики>".
     * Если команду выполнили не из игрока (консоль) — возвращает пустую строку.
     *
     * @param sp серверный игрок или null
     * @return строка-дополнение к выводу /companion state
     */
    private static String dreamStateSuffix(ServerPlayer sp)
    {
        if (sp == null)
        {
            return "";
        }
        CompoundTag data = sp.getPersistentData();
        return " dream=" + data.getBoolean("dream_in_progress")
                + " last_dream_time=" + data.getLong("last_dream_time");
    }

    /**
     * Выполняет /companion help: печатает список команд мода.
     *
     * @param source источник команды
     * @return количество выведенных строк справки
     */
    private static int showHelp(CommandSourceStack source)
    {
        source.sendSuccess(() -> Component.literal("§6=== Команды мода «Слухи» ==="), false);

        for (String line : HELP_LINES)
        {
            source.sendSuccess(() -> Component.literal(line), false);
        }

        return HELP_LINES.length;
    }

    /**
     * Выполняет /companion fragments: для каждого спутника печатает,
     * какие фрагменты тайны открыты.
     *
     * @param source источник команды
     * @return количество спутников
     */
    private static int showFragments(CommandSourceStack source)
    {
        ServerLevel level = source.getLevel();
        List<? extends CompanionEntity> list = findCompanions(level);

        if (list.isEmpty())
        {
            source.sendSuccess(() -> Component.literal("Спутника нет в мире"), false);
            return 0;
        }

        for (CompanionEntity companion : list)
        {
            // Заголовок со счётчиком: "Фрагменты тайны (2/4):"
            source.sendSuccess(() -> Component.literal(
                    "Фрагменты тайны (" + companion.getFragmentCount() + "/4):"), false);

            // Перебираем все фрагменты по порядку и печатаем по-русски:
            //  - открыт:   "  • Первый шаг — открыт"
            //  - закрыт:   "  • Правда — не открыт (Проживи вместе со Спутником один полный день.)"
            for (MysteryFragment fragment : MysteryFragment.values())
            {
                String line = companion.hasFragment(fragment)
                        ? "  • " + fragment.getTitle() + " — открыт"
                        : "  • " + fragment.getTitle() + " — не открыт (" + fragment.getHint() + ")";

                source.sendSuccess(() -> Component.literal(line), false);
            }
        }

        return list.size();
    }

    /**
     * Выполняет /companion forcefrag <name>: выдаёт указанный фрагмент всем спутникам.
     *
     * @param source источник команды
     * @param name   имя константы MysteryFragment (например, FRAG_1_ECHO)
     * @return количество спутников или 0 при ошибке
     */
    private static int forceFragment(CommandSourceStack source, String name)
    {
        // valueOf бросает IllegalArgumentException, если такого фрагмента нет.
        MysteryFragment fragment;
        try
        {
            fragment = MysteryFragment.valueOf(name);
        }
        catch (IllegalArgumentException e)
        {
            source.sendFailure(Component.literal("Неизвестный фрагмент: " + name));
            return 0;
        }

        List<? extends CompanionEntity> list = findCompanions(source.getLevel());
        if (list.isEmpty())
        {
            source.sendFailure(Component.literal("Спутника нет в мире"));
            return 0;
        }

        for (CompanionEntity companion : list)
        {
            companion.grantFragment(fragment);
        }

        // В сообщении используем русское название фрагмента, а не техническое имя.
        source.sendSuccess(() -> Component.literal("Выдан фрагмент: " + fragment.getTitle()), false);
        return list.size();
    }

    /**
     * Выполняет /companion forcefinal: доверие 100 и все 4 фрагмента у каждого спутника.
     * После этого достаточно ПКМ по спутнику, чтобы запустить финальный диалог.
     *
     * @param source источник команды
     * @return количество спутников
     */
    private static int forceFinal(CommandSourceStack source)
    {
        List<? extends CompanionEntity> list = findCompanions(source.getLevel());
        if (list.isEmpty())
        {
            source.sendFailure(Component.literal("Спутника нет в мире"));
            return 0;
        }

        for (CompanionEntity companion : list)
        {
            companion.setTrust(100);
            for (MysteryFragment fragment : MysteryFragment.values())
            {
                companion.grantFragment(fragment);
            }
        }

        source.sendSuccess(() -> Component.literal("Фрагменты и доверие выставлены. ПКМ по спутнику."), false);
        return list.size();
    }

    /**
     * Выполняет /companion choose <bond|release>: финальный выбор для всех спутников.
     *
     * @param source источник команды
     * @param choice "bond" (оставить) или "release" (отпустить)
     * @return количество спутников или 0 при ошибке
     */
    private static int choose(CommandSourceStack source, String choice)
    {
        if (!"bond".equals(choice) && !"release".equals(choice))
        {
            source.sendFailure(Component.literal("Неизвестный выбор: " + choice + " (нужно bond или release)"));
            return 0;
        }

        List<? extends CompanionEntity> list = findCompanions(source.getLevel());
        if (list.isEmpty())
        {
            source.sendFailure(Component.literal("Спутника нет в мире"));
            return 0;
        }

        for (CompanionEntity companion : list)
        {
            companion.applyFinalChoice(choice);
        }

        source.sendSuccess(() -> Component.literal("Выбор применён: " + choice), false);
        return list.size();
    }

    /**
     * Выполняет /companion recall:
     *  - если спутник ушёл (WITHDRAWN или leaving) — возвращает его к игроку;
     *  - если спутник на месте — сообщает «Спутник уже здесь»;
     *  - если спутника нет вовсе — создаёт нового рядом с игроком (доверие 25, ANXIOUS).
     *
     * @param source источник команды
     * @return количество возвращённых/созданных спутников
     */
    private static int recall(CommandSourceStack source)
    {
        ServerLevel level = source.getLevel();
        List<? extends CompanionEntity> list = findCompanions(level);

        // --- Спутника нет — создаём заново рядом с игроком ---
        if (list.isEmpty())
        {
            Player player = source.getPlayer();
            if (player == null)
            {
                source.sendFailure(Component.literal("Спутника нет, а создать его можно только рядом с игроком"));
                return 0;
            }

            CompanionEntity companion = ModEntities.COMPANION.get().create(level);
            if (companion == null)
            {
                source.sendFailure(Component.literal("Не удалось создать спутника"));
                return 0;
            }

            // Ставим в 3 блоках правее игрока на поверхности — как при первом входе в мир.
            BlockPos near = player.blockPosition().offset(3, 0, 0);
            BlockPos surface = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, near);
            companion.moveTo(surface.getX() + 0.5, surface.getY(), surface.getZ() + 0.5, 0, 0);
            companion.setPersistenceRequired();

            // Новый спутник насторожен: доверие 25 (returnTrust из конфига), настроение ANXIOUS.
            companion.setTrust(EchoConfig.RETURN_TRUST.get());
            companion.setMood(CompanionMood.ANXIOUS);

            level.addFreshEntity(companion);
            source.sendSuccess(() -> Component.literal("Спутник создан заново рядом с тобой"), false);
            return 1;
        }

        // --- Спутник есть: возвращаем только ушедших ---
        int returned = 0;
        for (CompanionEntity companion : list)
        {
            if (companion.getMood() == CompanionMood.WITHDRAWN || companion.isLeaving())
            {
                // Если спутника отпустили навсегда ("release"), recall сбрасывает
                // финальный выбор — иначе он тут же ушёл бы снова.
                if (companion.getFinalChoice() != null)
                {
                    companion.resetFinalState();
                }
                companion.returnToPlayer(level);
                returned++;
            }
        }

        if (returned == 0)
        {
            source.sendSuccess(() -> Component.literal("Спутник уже здесь"), false);
            return 0;
        }

        source.sendSuccess(() -> Component.literal("Спутник вернулся"), false);
        return returned;
    }

    /**
     * Выполняет /companion dream: принудительно запускает сон для игрока,
     * игнорируя шанс, кулдаун и кровать. Нужен для проверки снов.
     *
     * Если сон уже идёт (ACTIVE_DREAMS содержит игрока или стоит флаг
     * dream_in_progress) — выводится "Сон уже идёт." и новый сон поверх
     * активного НЕ запускается. Иначе вызывается triggerDream(sp, true),
     * и сообщение "Сон запущен." выводится только при успехе.
     *
     * @param source источник команды
     * @return 1 при успехе, 0 если команда выполнена не игроком или запуск не удался
     */
    private static int forceDream(CommandSourceStack source)
    {
        // Сон запускается для конкретного игрока, поэтому из консоли не работает.
        ServerPlayer sp = source.getPlayer();
        if (sp == null)
        {
            source.sendFailure(Component.literal("Команду может выполнить только игрок"));
            return 0;
        }

        // Сон уже идёт — не запускаем второй поверх активного.
        if (DreamSleepHandler.isDreamActive(sp) || DreamSleepHandler.isDreamInProgress(sp))
        {
            source.sendFailure(Component.literal("Сон уже идёт."));
            return 0;
        }

        // force = true: обходит кулдаун (last_dream_time), шанс и требование кровати.
        if (!DreamSleepHandler.triggerDream(sp, true))
        {
            source.sendFailure(Component.literal("Не удалось запустить сон."));
            return 0;
        }

        source.sendSuccess(() -> Component.literal("Сон запущен."), false);
        return 1;
    }

    /**
     * Выполняет /companion clear: полностью очищает список подслушанного
     * у игрока, который ввёл команду (ключ "echo_knowledge" в его persistent data).
     *
     * @param source источник команды
     * @return 1 при успехе, 0 если команда выполнена не игроком
     */
    private static int clearEavesdropped(CommandSourceStack source)
    {
        // Команда работает с данными конкретного игрока, поэтому из консоли её вызвать нельзя.
        Player player = source.getPlayer();
        if (player == null)
        {
            source.sendFailure(Component.literal("Команду может выполнить только игрок"));
            return 0;
        }

        // Удаляем ключ "echo_knowledge" из persistent data игрока.
        PlayerEchoKnowledge.clearEavesdropped(player);

        source.sendSuccess(() -> Component.literal("§7Подслушанное очищено."), false);
        return 1;
    }

    /**
     * Выполняет /companion quest: показывает текущую цель квестовой цепочки
     * игрока, который ввёл команду.
     *
     * @param source источник команды
     * @return 1 при успехе, 0 если команда выполнена не игроком
     */
    private static int showQuest(CommandSourceStack source)
    {
        // Прогресс квестов хранится у конкретного игрока, поэтому из консоли команда не работает.
        Player player = source.getPlayer();
        if (player == null)
        {
            source.sendFailure(Component.literal("Команду может выполнить только игрок"));
            return 0;
        }

        Quest current = QuestManager.getCurrentQuest(player);

        if (current == null)
        {
            source.sendSuccess(() -> Component.literal("§aВсе квесты пройдены."), false);
            return 1;
        }

        // Название, краткое описание и инструкция — только по-русски, без технических имён.
        String title = "§6Текущая цель: §f" + current.getTitle();
        String desc = "§7" + current.getShortDesc();
        String howTo = "§7Как: §f" + current.getHowTo();

        source.sendSuccess(() -> Component.literal(title), false);
        source.sendSuccess(() -> Component.literal(desc), false);
        source.sendSuccess(() -> Component.literal(howTo), false);
        return 1;
    }
}
