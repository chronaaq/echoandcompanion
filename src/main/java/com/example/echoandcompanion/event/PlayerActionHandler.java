package com.example.echoandcompanion.event;

import com.example.echoandcompanion.config.EchoConfig;
import com.example.echoandcompanion.core.ChatQueue;
import com.example.echoandcompanion.core.EchoEvent;
import com.example.echoandcompanion.core.EchoTrail;
import com.example.echoandcompanion.core.EchoTrailManager;
import com.example.echoandcompanion.core.Quest;
import com.example.echoandcompanion.core.QuestManager;
import com.example.echoandcompanion.entity.CompanionDialogue;
import com.example.echoandcompanion.entity.CompanionEntity;
import com.example.echoandcompanion.entity.CompanionMood;
import com.example.echoandcompanion.registry.ModEntities;
import com.example.echoandcompanion.registry.ModItems;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.List;

/**
 * Обработчик действий игрока, которые оставляют эхо-следы,
 * появления игрока в мире (спавн спутника и выдача книги)
 * и взаимодействия с спутником (еда, разговор, опровержение слухов, финал).
 *
 * Класс не является отдельным модом и не создаётся Forge автоматически:
 * его экземпляр регистрируется вручную на шине игровых событий
 * в конструкторе {@code EchoAndCompanion}:
 *
 *     MinecraftForge.EVENT_BUS.register(new PlayerActionHandler());
 *
 * Методы с аннотацией {@link SubscribeEvent} Forge вызывает сам,
 * когда в игре происходит соответствующее событие.
 */
public class PlayerActionHandler
{
    /** Задержка перед первым приветственным сообщением при входе: 60 тиков = 3 секунды. */
    private static final int STARTUP_DELAY_TICKS = 60;

    /** Интервал между строками туториала: 40 тиков = 2 секунды. */
    private static final int TUTORIAL_LINE_INTERVAL_TICKS = 40;

    /**
     * Реакция на смерть существа.
     * Срабатывает для любого живого существа, поэтому первым делом проверяем,
     * что его убил именно игрок.
     *
     * @param event событие смерти существа
     */
    @SubscribeEvent
    public void onLivingDeath(LivingDeathEvent event)
    {
        // getSource().getEntity() — тот, кто нанёс смертельный удар.
        // Если это не игрок (моб, кактус, падение, команда /kill и т.п.) —
        // след не создаём и выходим.
        // Конструкция "instanceof Player player" сразу проверяет тип и приводит объект к Player.
        if (!(event.getSource().getEntity() instanceof Player player))
        {
            return;
        }

        // Кого убили.
        LivingEntity victim = event.getEntity();

        // Враждебные мобы (зомби, скелеты, криперы и т.п.) — пропускаем, след не нужен.
        // Проверяем это первым, потому что Enemy — интерфейс, который реализуют
        // именно враждебные существа.
        if (victim instanceof Enemy)
        {
            return;
        }

        // Определяем тип события по тому, кого убили.
        EchoEvent echoEvent;

        if (victim instanceof Villager)
        {
            // Житель — самое громкое событие из убийств.
            echoEvent = EchoEvent.KILL_VILLAGER;
        }
        else if (victim instanceof Animal)
        {
            // Животное (корова, свинья, овца и т.п.).
            echoEvent = EchoEvent.KILL_ANIMAL;
        }
        else
        {
            // Все остальные (например, другой игрок, голем, житель-зомби и т.п.).
            echoEvent = EchoEvent.KILL_MOB;
        }

        // След оставляем в точке, где погибло существо.
        // Отдельный «гарантированный слух» для спутника здесь не нужен:
        // спутник сам подберёт этот след (collectFromTrails) и превратит в слух.
        createTrail(player, victim.blockPosition(), echoEvent);

        // --- Квест Q1: убийство животного ---
        // Отмечаем только для животных (корова, свинья, овца и т.п.) и только на сервере.
        if (victim instanceof Animal && player instanceof ServerPlayer sp)
        {
            // Для самого первого убийства животного добавляем атмосферную строку.
            boolean firstAnimalKill = !sp.getPersistentData().getBoolean("q1_killed_animal");
            if (firstAnimalKill)
            {
                // Мелкое атмосферное уведомление — в action bar, чтобы не засорять чат
                // и не сдвигать очередь важных сообщений (квест + реплика спутника).
                ChatQueue.actionBar(sp, "§7§o(Слух об этом уже пошёл по миру...)");
            }

            // Ставит флаг q1_killed_animal и, если это текущий квест, засчитывает его.
            QuestManager.markKilledAnimal(sp);
        }
    }

    /**
     * Реакция на разрушение блока игроком.
     * Нас интересуют только брёвна (и другая древесина из тега LOGS).
     *
     * @param event событие разрушения блока
     */
    @SubscribeEvent
    public void onBlockBreak(BlockEvent.BreakEvent event)
    {
        // Событие приходит только с сервера, игрок всегда есть.
        // Но на всякий случай проверим, чтобы не получить NullPointerException.
        Player player = event.getPlayer();
        if (player == null)
        {
            return;
        }

        // BlockTags.LOGS — стандартный тег Minecraft со всеми брёвнами,
        // обтёсанными брёвнами и корой. state.is(тег) проверяет,
        // относится ли блок к этому тегу.
        if (!event.getState().is(BlockTags.LOGS))
        {
            return;
        }

        // След оставляем в позиции срубленного бревна.
        createTrail(player, event.getPos(), EchoEvent.CHOP_TREE);
    }

    /**
     * Реакция на вход игрока в мир (одиночная игра или сервер).
     *
     * Всё, что меняет мир, делаем сразу:
     *  1. Если в этом измерении ещё нет спутника — создаём его в трёх блоках
     *     от игрока на поверхности.
     *  2. Если игрок ещё ни разу не получал Книгу Слухов — выдаём её
     *     (флаг "echo_book_given" в persistent data игрока).
     *  3. Если туториал ещё не показывали — ставим флаг "tutorial_shown".
     *
     * Стартовый поток сообщений сделан компактным:
     *  - через STARTUP_DELAY_TICKS (60 тиков = 3 сек) приходит ОДНО сообщение
     *    «§6=== Слухи === §7Спутник рядом. ПКМ — поговорить. Книга Слухов в инвентаре.»;
     *    отдельных сообщений про появление спутника и книгу больше нет — они уже
     *    включены в эту строку;
     *  - ещё через 40, 80 и 120 тиков (2, 4 и 6 сек) через ChatQueue приходят
     *    остальные 3 строки туториала (про еду, Shift+ПКМ и текущую цель).
     *
     * При повторном входе (флаг tutorial_shown уже стоит) в чат ничего не шлём.
     *
     * @param event событие входа игрока
     */
    @SubscribeEvent
    public void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event)
    {
        // event.getEntity() у PlayerLoggedInEvent уже возвращает Player,
        // поэтому проверка instanceof здесь не нужна (и компилятор её не пропустит).
        Player player = event.getEntity();

        // Событие может прийти и на клиенте — там сущности создавать нельзя.
        if (player.level().isClientSide())
        {
            return;
        }

        // Работаем только с серверным миром.
        if (!(player.level() instanceof ServerLevel level))
        {
            return;
        }

        // Миграция сохранений: в цепочку квестов добавлен первый квест Q0_TALK,
        // поэтому старые номера прогресса нужно сдвинуть, а новому игроку явно
        // выставить 0 (Q0_TALK). Повторно миграция не выполняется (флаг quest_v2_migrated).
        QuestManager.migrateIfNeeded(player);

        // --- 1. Спавн спутника (сразу, без отдельного сообщения в чат) ---

        // Проверяем, есть ли уже спутник в этом измерении.
        // getEntities(тип, фильтр): e -> true означает «подходит любой».
        boolean exists = !level.getEntities(ModEntities.COMPANION.get(), e -> true).isEmpty();

        if (!exists)
        {
            // Создаём сущность через её тип. create() может вернуть null,
            // если что-то пошло не так (например, тип не зарегистрирован).
            CompanionEntity companion = ModEntities.COMPANION.get().create(level);
            if (companion != null)
            {
                // Точка на 3 блока правее (по оси +X) от игрока.
                BlockPos near = player.blockPosition().offset(3, 0, 0);

                // getHeightmapPos находит поверхность (верхний блок, на который можно встать)
                // в этой колонке. MOTION_BLOCKING_NO_LEAVES — «блоки, мешающие движению,
                // кроме листвы» (чтобы спутник не появился на верхушке дерева).
                BlockPos surface = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, near);

                // Ставим сущность в центр блока поверхности.
                // moveTo(x, y, z, yaw, pitch): X/Z — центр блока (+0.5), Y — высота поверхности.
                companion.moveTo(surface.getX() + 0.5, surface.getY(), surface.getZ() + 0.5, 0, 0);

                // На всякий случай ещё раз включаем сохранение сущности при выгрузке чанков.
                companion.setPersistenceRequired();

                // Добавляем сущность в мир (без этого она существовать не будет).
                level.addFreshEntity(companion);
            }
        }

        // --- 2. Выдача Книги Слухов (один раз на игрока, сразу) ---

        if (!player.getPersistentData().getBoolean("echo_book_given"))
        {
            // Ставим флаг, чтобы при следующем входе книгу второй раз не выдавать.
            player.getPersistentData().putBoolean("echo_book_given", true);

            // Проверяем, нет ли уже книги в инвентаре (вдруг игрок как-то получил её раньше).
            boolean alreadyHasBook = false;
            for (int i = 0; i < player.getInventory().getContainerSize(); i++)
            {
                // is(предмет) проверяет, что в слоте лежит именно этот предмет.
                if (player.getInventory().getItem(i).is(ModItems.ECHO_BOOK.get()))
                {
                    alreadyHasBook = true;
                    break;
                }
            }

            if (!alreadyHasBook)
            {
                // new ItemStack(предмет) — один экземпляр предмета.
                player.getInventory().add(new ItemStack(ModItems.ECHO_BOOK.get()));
            }
        }

        // --- 3. Обучение (туториал) — один раз на игрока ---

        // Флаг "tutorial_shown" в persistent data не даёт показывать туториал повторно.
        if (player.getPersistentData().getBoolean("tutorial_shown"))
        {
            return;
        }
        player.getPersistentData().putBoolean("tutorial_shown", true);

        // Дальше нужен серверный игрок и планировщик сервера.
        if (!(player instanceof ServerPlayer sp))
        {
            return;
        }

        MinecraftServer server = level.getServer();
        int firstMessageTick = server.getTickCount() + STARTUP_DELAY_TICKS;

        // Через 60 тиков — одно компактное приветственное сообщение (немедленно,
        // чтобы оно точно открыло поток и не ждало очередь).
        server.tell(new TickTask(firstMessageTick, () ->
        {
            if (!sp.isRemoved())
            {
                ChatQueue.enqueue(sp,
                        "§6=== Слухи === §7Спутник рядом. ПКМ — поговорить. Книга Слухов в инвентаре.",
                        true);
            }
        }));

        // Остальные 3 строки туториала — через ChatQueue с интервалом 40 тиков.
        scheduleTutorial(sp, firstMessageTick);
    }

    /**
     * Планирует показ остальных строк туториала (после компактного приветствия).
     * Первая строка выйдет через 40 тиков после заголовка, следующая — ещё через 40 и т.д.
     * Каждая строка кладётся в общую очередь чата (ChatQueue.enqueue), чтобы не слипаться
     * с другими сообщениями мода.
     *
     * @param player           игрок, которому пишем
     * @param firstMessageTick тик, на котором выходит первое сообщение
     */
    private void scheduleTutorial(ServerPlayer player, int firstMessageTick)
    {
        String[] tutorialLines = {
                "§7ПКМ по Спутнику — поговорить. С едой в руке — покормить.",
                "§7Shift+ПКМ — опровергнуть слух. Книга Слухов — что он о тебе знает.",
                "§6Текущая цель: §fПоговори со Спутником §7— Нажми ПКМ по Спутнику."
        };

        MinecraftServer server = player.level().getServer();
        if (server == null)
        {
            return;
        }

        for (int i = 0; i < tutorialLines.length; i++)
        {
            // Переменная должна быть неизменной (final), чтобы лямбда её захватила.
            final String line = tutorialLines[i];
            // Каждая следующая строка — через 40 тиков (2 секунды) после предыдущей.
            int tick = firstMessageTick + TUTORIAL_LINE_INTERVAL_TICKS * (i + 1);
            server.tell(new TickTask(tick, () ->
            {
                if (!player.isRemoved())
                {
                    ChatQueue.enqueue(player, line, false);
                }
            }));
        }
    }

    /**
     * Очищает очередь сообщений игрока при выходе из мира,
     * чтобы старые сообщения не всплыли при следующем входе.
     *
     * @param event событие выхода игрока
     */
    @SubscribeEvent
    public void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event)
    {
        if (event.getEntity() instanceof ServerPlayer sp)
        {
            ChatQueue.clear(sp);
        }
    }

    /**
     * Реакция на ПКМ игрока по спутнику (любое взаимодействие).
     *
     * Сначала проверяется универсальный кулдаун COMPANION_INTERACT_COOLDOWN_TICKS
     * (по умолчанию 10 тиков = 0.5 секунды): если игрок кликает слишком часто,
     * ПКМ тихо блокируется без сообщений в чат. Кулдаун общий для ВСЕХ веток:
     * разговора, кормления, опровержения слуха (Shift+ПКМ) и финальных строк.
     *
     * После прохождения кулдауна порядок веток такой:
     *  1. Shift + ПКМ — попытка опровергнуть худший слух об игроке;
     *  2. если финал уже запущен, но выбор не сделан — показать финальные строки ещё раз;
     *  3. еда в руке — покормить (голод +20, доверие +4/+7, настроение CALM/HAPPY);
     *  4. если все условия финала выполнены — запустить финал;
     *  5. иначе — обычный разговор (реплика о новом фрагменте + реплики по настроению/слухам).
     *
     * @param event событие взаимодействия с сущностью
     */
    @SubscribeEvent
    public void onCompanionInteract(PlayerInteractEvent.EntityInteract event)
    {
        // Реагируем только на спутника; на остальных сущностей не влияем.
        if (!(event.getTarget() instanceof CompanionEntity companion))
        {
            return;
        }

        // Событие приходит для обеих рук (MAIN_HAND и OFF_HAND).
        // Обрабатываем только основную руку, а вторую отменяем с результатом SUCCESS,
        // чтобы ванильная логика не запускала взаимодействие второй рукой
        // (иначе сообщения и кормление срабатывали бы дважды за один клик).
        if (event.getHand() != InteractionHand.MAIN_HAND)
        {
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.SUCCESS);
            return;
        }

        // Всё делаем только на сервере: на клиенте данные разошлись бы с сервером.
        if (event.getLevel().isClientSide())
        {
            return;
        }

        // Работаем только с серверным игроком (у него есть persistent data и т.п.).
        if (!(event.getEntity() instanceof ServerPlayer player))
        {
            return;
        }

        // Наблюдатель (спектатор) ни с кем не взаимодействует.
        if (player.isSpectator())
        {
            return;
        }

        // --- Универсальный кулдаун на все ПКМ по спутнику ---
        // Игровое время в тиках: 20 тиков = 1 секунда.
        long now = event.getLevel().getGameTime();
        long cooldown = EchoConfig.COMPANION_INTERACT_COOLDOWN_TICKS.get();

        // Слишком частый клик — тихо блокируем, без сообщений в чат.
        if (now - companion.getLastInteractTime() < cooldown)
        {
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.SUCCESS);
            return;
        }

        // Запоминаем время этого взаимодействия — следующие ПКМ будут ждать кулдаун.
        companion.setLastInteractTime(now);

        // Любое успешное взаимодействие (прошедшее кулдаун): спутник запоминает,
        // что с ним уже общались (имя над головой меняется с подсказки на обычное),
        // а игроку засчитывается первый квест Q0_TALK «Поговори со Спутником».
        markTalkedToCompanion(companion, player);

        Level level = event.getLevel();
        ItemStack stack = event.getItemStack();

        // --- 1. Shift + ПКМ: опровержение слуха ---
        // isShiftKeyDown() — зажат ли Shift. Игрок как бы говорит: «это неправда».
        // Отдельного кулдауна по системному времени больше нет: сработал общий выше.
        if (player.isShiftKeyDown())
        {
            int result = companion.attemptDeny(player);

            if (result == 1)
            {
                ChatQueue.enqueue(player, "<Спутник> Хорошо... я тебе верю.", false);
            }
            else if (result == -1)
            {
                ChatQueue.enqueue(player, "<Спутник> Не знаю, можно ли тебе верить...", false);
            }
            else
            {
                ChatQueue.enqueue(player, "<Спутник> Мне нечего опровергать.", false);
            }

            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.SUCCESS);
            return;
        }

        // --- 2. Финал запущен, но выбор ещё не сделан ---
        if (companion.isFinalTriggered() && companion.getFinalChoice() == null)
        {
            // Если строки уже полностью проиграны и сейчас ничего не идёт —
            // не повторяем весь диалог, а одной строкой напоминаем про выбор.
            if (!companion.isFinalPlaying() && companion.hasPlayedFinalLines())
            {
                ChatQueue.enqueueImmediate(player,
                        "§7Сделай выбор: /companion choose bond или /companion choose release");
            }
            else
            {
                // Если проигрывание уже идёт, playFinalLines сам не запустит
                // вторую цепочку, а коротко напомнит "Что ты выберешь?".
                companion.playFinalLines(player);
            }

            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.SUCCESS);
            return;
        }

        // --- 3. Кормление ---
        // isEdible() — true, если предмет можно съесть (у него есть FoodProperties).
        if (stack.isEdible() && stack.getCount() > 0)
        {
            // Если сейчас идёт обучающий квест «Покорми Спутника» — принимаем еду
            // даже от сытого спутника (голод при этом всё равно не поднимется выше 100).
            // Без этой поблажки квест можно было бы застрять: новый спутник сыт (70..100),
            // а порог сытости — feedMinHunger (85).
            boolean isTutorialFeed = QuestManager.getCurrentQuest(player) == Quest.Q2_FEED_COMPANION;

            // Сытый спутник еду не берёт: предмет не тратится, доверие не растёт.
            if (companion.getHunger() >= EchoConfig.FEED_MIN_HUNGER.get() && !isTutorialFeed)
            {
                ChatQueue.enqueue(player, "<Спутник> Я сыт.", false);
                event.setCanceled(true);
                event.setCancellationResult(InteractionResult.SUCCESS);
                return;
            }

            // В креативе еда не тратится, в выживании — уменьшаем количество на 1.
            if (!player.isCreative())
            {
                stack.shrink(1);
            }

            // Был ли спутник обижен или встревожен до угощения.
            CompanionMood before = companion.getMood();
            boolean wasAngry = before == CompanionMood.OFFENDED || before == CompanionMood.ANXIOUS;

            // Еда утоляет голод (но не выше 100 — clamp внутри feed)
            // и «прощает» одно недавнее убийство животного.
            companion.feed(20);

            // Доверие за кормление растёт не чаще, чем раз в feedTrustCooldown тиков,
            // и с учётом дневного лимита/потолка от негативных слухов (addTrustCapped).
            long feedNow = level.getGameTime();
            if (feedNow - companion.getLastFeedTrustTime() >= EchoConfig.FEED_TRUST_COOLDOWN.get())
            {
                companion.addTrustCapped(wasAngry ? 7 : 4);
                companion.setLastFeedTrustTime(feedNow);
            }

            // Успокоили — CALM; просто порадовали — HAPPY.
            companion.setMood(wasAngry ? CompanionMood.CALM : CompanionMood.HAPPY);

            ChatQueue.enqueue(player,
                    "<Спутник> " + (wasAngry ? "Спасибо... мне полегче." : "Спасибо!"), false);

            // --- Квест Q2: покормить спутника ---
            // Отмечаем только после успешного кормления (сытого спутника
            // ветка выше отсекает до этого места).
            QuestManager.markFedCompanion(player);

            // Отменяем событие, чтобы предмет не «использовался» ещё и как обычная еда.
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.SUCCESS);
            return;
        }

        // --- 4. Проверка условий финала ---
        // tryTriggerFinal вернёт true один раз: доверие >= 80 и собраны все 4 фрагмента.
        if (companion.tryTriggerFinal(player))
        {
            // Заголовок показываем сразу одним сообщением.
            ChatQueue.enqueueImmediate(player, "§6=== Что-то изменилось ===");

            // А пошаговый диалог запускаем через 10 тиков, чтобы строки
            // не смешивались с заголовком и текущим ПКМ-взаимодействием.
            // playFinalLines вызывается ровно один раз (tryTriggerFinal сам его не зовёт).
            MinecraftServer server = level.getServer();
            if (server != null)
            {
                server.tell(new TickTask(server.getTickCount() + 10, () ->
                {
                    if (!companion.isRemoved() && companion.isAlive() && !player.isRemoved())
                    {
                        companion.playFinalLines(player);
                    }
                }));
            }
            else
            {
                companion.playFinalLines(player);
            }

            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.SUCCESS);
            return;
        }

        // --- 5. Обычный разговор ---
        // Если спутник недавно открыл фрагмент тайны — сначала произносит его реплику.
        String pendingFragmentLine = companion.consumePendingFragmentLine();
        if (pendingFragmentLine != null)
        {
            ChatQueue.enqueue(player, "<Спутник> " + pendingFragmentLine, false);
        }

        List<String> lines = CompanionDialogue.getDialogue(companion, player);
        for (String line : lines)
        {
            ChatQueue.enqueue(player, "<Спутник> " + line, false);
        }

        // Небольшая прибавка к доверию за разговор — не чаще раза в talkTrustCooldown тиков
        // (по умолчанию 6000 тиков = 5 минут) и с учётом дневного лимита/потолка.
        long talkNow = level.getGameTime();
        if (talkNow - companion.getLastTalkTrustTime() >= EchoConfig.TALK_TRUST_COOLDOWN.get())
        {
            companion.addTrustCapped(1);
            companion.setLastTalkTrustTime(talkNow);
        }

        // Отменяем ванильное взаимодействие.
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);
    }

    /**
     * Отмечает факт взаимодействия игрока со спутником:
     *  - в persistent data спутника ставит флаг "has_been_talked_to" (после него
     *    имя над головой перестаёт быть подсказкой «(ПКМ — поговорить)»);
     *  - если игрок ещё не выполнял Q0_TALK, засчитывает квест (markTalkedCompanion).
     *
     * @param companion спутник, с которым взаимодействовали
     * @param player    игрок
     */
    private static void markTalkedToCompanion(CompanionEntity companion, Player player)
    {
        CompoundTag companionData = companion.getPersistentData();
        if (!companionData.getBoolean("has_been_talked_to"))
        {
            companionData.putBoolean("has_been_talked_to", true);
        }

        // Не вызываем markTalkedCompanion повторно, чтобы не крутить проверку квеста каждый ПКМ.
        if (!player.getPersistentData().getBoolean("q0_talked"))
        {
            QuestManager.markTalkedCompanion(player);
        }
    }

    /**
     * Создаёт новый эхо-след и добавляет его в хранилище мира.
     *
     * @param player    игрок, чьё действие записываем
     * @param pos       позиция события
     * @param echoEvent тип события
     */
    private void createTrail(Player player, BlockPos pos, EchoEvent echoEvent)
    {
        // Следы хранятся только на сервере. Если действие почему-то
        // выполняется на клиенте (level — не ServerLevel), просто выходим.
        // "instanceof ServerLevel serverLevel" проверяет тип и сразу приводит level к ServerLevel.
        if (!(player.level() instanceof ServerLevel serverLevel))
        {
            return;
        }

        // Текущее игровое время мира (в тиках) — «время рождения» следа.
        // По нему потом считается старение.
        long gameTime = serverLevel.getGameTime();

        // Создаём след с максимальной силой (100) и флагом consumed = false.
        // pos.immutable() гарантирует, что координаты не изменятся позже.
        EchoTrail trail = new EchoTrail(
                echoEvent,
                player.getUUID(),
                pos.immutable(),
                gameTime,
                EchoTrail.MAX_STRENGTH,
                false
        );

        // get(serverLevel) сам возьмёт общее хранилище Overworld,
        // так что следы из любого измерения попадут в один список.
        EchoTrailManager.get(serverLevel).addTrail(trail);
    }
}
