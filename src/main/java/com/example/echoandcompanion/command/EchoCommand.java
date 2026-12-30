package com.example.echoandcompanion.command;

import com.example.echoandcompanion.config.EchoConfig;
import com.example.echoandcompanion.core.EchoEvent;
import com.example.echoandcompanion.core.EchoTrail;
import com.example.echoandcompanion.core.EchoTrailManager;
import com.example.echoandcompanion.core.NotesState;
import com.example.echoandcompanion.event.WorldNotesHandler;
import com.example.echoandcompanion.rumor.MobRumorStorage;
import com.example.echoandcompanion.rumor.Rumor;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;

import java.util.List;

/**
 * Отладочная команда /echo.
 *
 * Умеет следующее:
 *   /echo trail                                — показать эхо-следы в мире;
 *   /echo inspect <моб>                        — показать слухи у моба
 *                                                (например, /echo inspect @e[type=echoandcompanion:companion]);
 *   /echo addrumor <моб> <event_id>            — выдать мобу слух о событии от имени игрока;
 *   /echo note                                 — принудительно создать записку рядом с игроком;
 *   /echo notes                                — показать состояние записок (последний день, настройки).
 *
 * Требует прав оператора (уровень 2, как у /give, /tp и т.п.):
 * обычный игрок без OP команду не увидит и не сможет выполнить.
 */
public final class EchoCommand
{
    /** Сколько следов максимум печатать в чат, чтобы не засыпать чат простынёй. */
    private static final int MAX_DISPLAYED_TRAILS = 10;

    /**
     * Утилитарный класс: запрещаем создавать экземпляры.
     */
    private EchoCommand()
    {
    }

    /**
     * Регистрирует команду /echo в диспетчере команд.
     * Вызывается из {@code ModCommands} при событии RegisterCommandsEvent,
     * когда сервер (или одиночная игра) собирает список всех команд.
     *
     * @param dispatcher диспетчер команд Minecraft (Brigadier)
     */
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher)
    {
        dispatcher.register(
                // Корневой литерал — слово "echo".
                Commands.literal("echo")
                        // Команда доступна только тем, у кого есть право уровня 2 (операторы).
                        // hasPermission(2) — стандартная проверка прав в Minecraft.
                        .requires(source -> source.hasPermission(2))
                        // Подкоманда "trail": /echo trail
                        .then(Commands.literal("trail")
                                // executes — что выполнить, когда игрок ввёл /echo trail без аргументов.
                                // ctx — контекст команды, ctx.getSource() — источник (сервер, игрок, консоль).
                                .executes(context -> showTrails(context.getSource())))
                        // Подкоманда "inspect": /echo inspect <моб>
                        .then(Commands.literal("inspect")
                                // EntityArgument.entity() — аргумент-сущность.
                                // Игрок может писать @e[type=...], ник игрока или @e с фильтром.
                                .then(Commands.argument("mob", EntityArgument.entity())
                                        .executes(context -> inspectMob(
                                                context.getSource(),
                                                // EntityArgument.getEntity достаёт выбранную сущность из контекста.
                                                EntityArgument.getEntity(context, "mob")
                                        ))))
                        // Подкоманда "addrumor": /echo addrumor <моб> <event_id>
                        .then(Commands.literal("addrumor")
                                .then(Commands.argument("mob", EntityArgument.entity())
                                        .then(Commands.argument("event_id", StringArgumentType.word())
                                                .executes(context -> addRumor(
                                                        context.getSource(),
                                                        EntityArgument.getEntity(context, "mob"),
                                                        StringArgumentType.getString(context, "event_id")
                                                )))))
                        // Подкоманда "note": /echo note — принудительно создать записку рядом с игроком.
                        .then(Commands.literal("note")
                                .executes(context -> spawnNote(context.getSource())))
                        // Подкоманда "notes": /echo notes — показать состояние записок.
                        .then(Commands.literal("notes")
                                .executes(context -> showNotes(context.getSource())))
        );
    }

    /**
     * Выполняет /echo trail: выводит в чат количество следов и первые
     * {@link #MAX_DISPLAYED_TRAILS} штук в читаемом виде.
     *
     * @param source источник команды (обычно игрок или консоль сервера)
     * @return количество следов в мире (это значение Minecraft считает «результатом» команды)
     */
    private static int showTrails(CommandSourceStack source)
    {
        // Берём измерение, из которого выполнена команда (Обычный мир, Незер и т.д.).
        // Менеджер всё равно вернёт общее хранилище Overworld — следы едины для всех измерений.
        ServerLevel level = source.getLevel();

        // Список всех следов (только для чтения — менять его напрямую нельзя).
        List<EchoTrail> trails = EchoTrailManager.get(level).getAll();

        // sendSuccess принимает Supplier<Component>, чтобы текст создавался только
        // при реальной отправке. Второй аргумент false — не дублировать в лог сервера.
        source.sendSuccess(() -> Component.literal("Следов в мире: " + trails.size()), false);

        // Показываем не больше MAX_DISPLAYED_TRAILS следов.
        int shown = Math.min(trails.size(), MAX_DISPLAYED_TRAILS);

        for (int i = 0; i < shown; i++)
        {
            EchoTrail trail = trails.get(i);

            // Формат строки:
            //   [event_id] pos=X,Y,Z str=N consumed=true/false
            String line = "  [" + trail.getEvent().getId() + "]"
                    + " pos=" + trail.getPos().getX()
                    + "," + trail.getPos().getY()
                    + "," + trail.getPos().getZ()
                    + " str=" + trail.getStrength()
                    + " consumed=" + trail.isConsumed();

            source.sendSuccess(() -> Component.literal(line), false);
        }

        // Результат команды — общее число следов (даже если показали только 10).
        return trails.size();
    }

    /**
     * Выполняет /echo inspect <сущность>: показывает слухи, которые моб запомнил.
     *
     * @param source источник команды
     * @param entity выбранная сущность (может быть любым существом)
     * @return количество слухов у моба (или 0, если это не моб)
     */
    private static int inspectMob(CommandSourceStack source, Entity entity)
    {
        // Слухи бывают только у мобов — если выбрали, например, лодку или игрока, сообщаем об этом.
        if (!(entity instanceof Mob mob))
        {
            source.sendFailure(Component.literal("Это не моб"));
            return 0;
        }

        // Тип моба и его UUID — чтобы было видно, кого именно мы проверяем.
        source.sendSuccess(() -> Component.literal(
                "Моб: " + mob.getType().toShortString() + " id=" + mob.getUUID()), false);

        List<Rumor> rumors = MobRumorStorage.getRumors(mob);

        source.sendSuccess(() -> Component.literal("Слухов у моба: " + rumors.size()), false);

        for (Rumor rumor : rumors)
        {
            // "видел" — если моб сам был свидетелем события, "слышал" — если узнал от другого.
            String line = "  [" + rumor.getEvent().getId() + "]"
                    + " rel=" + rumor.getReliability()
                    + " " + (rumor.isDirectWitness() ? "видел" : "слышал");

            source.sendSuccess(() -> Component.literal(line), false);
        }

        return rumors.size();
    }

    /**
     * Выполняет /echo addrumor <моб> <event_id>: добавляет мобу слух о событии
     * от имени игрока, который ввёл команду.
     *
     * @param source   источник команды
     * @param entity   выбранная сущность (должна быть мобом)
     * @param event_id строковый идентификатор события (например, "kill_animal")
     * @return 1 при успехе, 0 при ошибке
     */
    private static int addRumor(CommandSourceStack source, Entity entity, String event_id)
    {
        // Слухи можно добавлять только мобам.
        if (!(entity instanceof Mob mob))
        {
            source.sendFailure(Component.literal("Это не моб"));
            return 0;
        }

        // Ищем событие по строковому id; неизвестный id — ошибка команды.
        EchoEvent event = EchoEvent.byId(event_id);
        if (event == null)
        {
            source.sendFailure(Component.literal("Неизвестный слух: " + event_id));
            return 0;
        }

        // Команда создаёт слух от имени игрока, поэтому из консоли её выполнять нельзя.
        Player player = source.getPlayer();
        if (player == null)
        {
            source.sendFailure(Component.literal("Команду может выполнить только игрок"));
            return 0;
        }

        // Слух: событие, UUID игрока, UUID и тип моба-источника, надёжность 80,
        // directWitness = false (моб якобы узнал это от другого).
        Rumor rumor = new Rumor(
                event,
                player.getUUID(),
                mob.getUUID(),
                mob.getType().toString(),
                80,
                false
        );

        // Сохраняем слух в памяти моба (persistent data).
        MobRumorStorage.addRumor(mob, rumor);

        source.sendSuccess(() -> Component.literal(
                "Добавлен слух " + event_id + " мобу " + mob.getType().toShortString()), false);
        return 1;
    }

    /**
     * Выполняет /echo note: принудительно спавнит записку в 6–10 блоках
     * от игрока, который ввёл команду.
     *
     * @param source источник команды
     * @return 1 при успехе, 0 если игрок не найден или место не найдено
     */
    private static int spawnNote(CommandSourceStack source)
    {
        Player player = source.getPlayer();
        if (player == null)
        {
            source.sendFailure(Component.literal("Команду может выполнить только игрок"));
            return 0;
        }

        ServerLevel level = source.getLevel();
        BlockPos pos = WorldNotesHandler.spawnNoteNear(level, player);

        if (pos == null)
        {
            source.sendFailure(Component.literal("Не удалось найти место"));
            return 0;
        }

        source.sendSuccess(() -> Component.literal(
                "Записка создана в " + pos.getX() + " " + pos.getY() + " " + pos.getZ()), false);
        return 1;
    }

    /**
     * Выполняет /echo notes: показывает последний день попытки спавна записки
     * (из NotesState) и текущие настройки записок из конфига.
     *
     * @param source источник команды
     * @return 1 при успехе
     */
    private static int showNotes(CommandSourceStack source)
    {
        ServerLevel level = source.getLevel();
        NotesState state = NotesState.get(level);
        long lastDay = state.getLastNoteDay();

        String lastDayText = (lastDay < 0L) ? "попыток ещё не было" : String.valueOf(lastDay);

        source.sendSuccess(() -> Component.literal(
                "Записки: последний день попытки = " + lastDayText), false);
        source.sendSuccess(() -> Component.literal(
                "Интервал: " + EchoConfig.NOTE_INTERVAL_DAYS.get() + " дн., шанс: "
                        + EchoConfig.NOTE_CHANCE.get() + "%, радиус: "
                        + EchoConfig.NOTE_RADIUS.get() + " блоков"), false);
        return 1;
    }
}
