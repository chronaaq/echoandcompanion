package com.example.echoandcompanion.event;

import com.example.echoandcompanion.core.ChatQueue;
import com.example.echoandcompanion.entity.CompanionEntity;
import com.example.echoandcompanion.entity.CompanionMood;
import com.example.echoandcompanion.registry.ModEntities;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.List;
import java.util.Locale;

/**
 * Обработчик «привычек» спутника и связанных с ними механик этапа 8:
 *  - привычки игрока рядом со спутником (бег, крадущийся шаг, неподвижность);
 *  - ревность спутника, когда игрок подолгу стоит рядом с другим мобом;
 *  - обещания вернуться (сказанные в чате), которые спутник ждёт 10 минут;
 *  - дневник спутника, который обновляется раз в игровой день;
 *  - подсчёт срубленных игроком деревьев.
 *
 * Экземпляр регистрируется на шине игровых событий в EchoAndCompanion:
 *     MinecraftForge.EVENT_BUS.register(new HabitsHandler());
 */
public class HabitsHandler
{
    /** Как часто обрабатывать привычки/ревность/обещания: 20 тиков = 1 секунда. */
    private static final int CHECK_INTERVAL = 20;

    /** Радиус, в котором спутник замечает своего игрока. */
    private static final double PLAYER_RADIUS = 32.0D;

    /** Радиус, в котором игрок считается «рядом» с другим мобом (для ревности). */
    private static final double JEALOUSY_MOB_RADIUS = 4.0D;

    /** Как часто проверять ревность: 40 тиков = 2 секунды. */
    private static final int JEALOUSY_INTERVAL = 40;

    /** Сколько тиков ревности нужно, чтобы спутник заревновал. */
    private static final int JEALOUSY_LIMIT = 200;

    /** Сколько тиков спутник ждёт обещанного возвращения: 12000 = 10 минут. */
    private static final long PROMISE_WAIT_TICKS = 12000L;

    /** Радиус, в котором игрок считается «вернувшимся» к спутнику. */
    private static final double PROMISE_NEAR_RADIUS = 10.0D;

    /** Момент внутри игрового дня, когда спутник пишет запись в дневник. */
    private static final long DIARY_TIME_OF_DAY = 1000L;

    /** Длина одних игровых суток в тиках. */
    private static final long DAY_LENGTH = 24000L;

    /** Сколько срубленных деревьев нужно, чтобы привычка считалась заметной. */
    private static final int HABIT_THRESHOLD = 200;

    /** Фразы в чате, которые спутник воспринимает как обещание вернуться. */
    private static final String[] PROMISE_PHRASES = {
            "я вернусь",
            "я приду",
            "я скоро",
            "подожди меня",
            "я не уйду",
            "вернусь"
    };

    /** Отрицания: если в сообщении есть любая из этих фраз, обещанием оно не считается. */
    private static final String[] NEGATION_PHRASES = {
            "не вернусь",
            "не приду",
            "не скоро",
            "не подожди"
    };

    /** Кулдаун на реакцию спутника (и на обновление promise_time): 6000 тиков = 5 минут. */
    private static final long PROMISE_REPLY_COOLDOWN_TICKS = 6000L;

    /** Задержка перед ответом «Я подожду.»: 25 тиков = 1.25 секунды (после сообщения игрока). */
    private static final int PROMISE_REPLY_DELAY_TICKS = 25;

    /**
     * Событие тика уровня. Работаем только на сервере и только в конце тика.
     * Раз в 20 тиков обновляем привычки, ревность, обещания и дневник
     * для каждого спутника в этом измерении.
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

        long gameTime = level.getGameTime();
        long dayTime = level.getDayTime();

        // Всю логику привычек делаем раз в 20 тиков (раз в секунду).
        if (gameTime % CHECK_INTERVAL != 0L)
        {
            return;
        }

        // Получаем всех спутников, которые сейчас загружены в этом измерении.
        List<? extends CompanionEntity> companions =
                level.getEntities(ModEntities.COMPANION.get(), e -> true);

        for (CompanionEntity companion : companions)
        {
            // Persistent data спутника — это NBT-тег, который сохраняется вместе с существом.
            CompoundTag companionData = companion.getPersistentData();

            // Ближайший игрок в радиусе 32 блоков (может быть null, если игрока рядом нет).
            Player nearestPlayer = level.getNearestPlayer(companion, PLAYER_RADIUS);

            if (nearestPlayer != null)
            {
                updateHabits(companionData, nearestPlayer);
                updateJealousy(level, companion, companionData, nearestPlayer, gameTime);
                updatePromise(companion, companionData, nearestPlayer, gameTime);
            }
            else
            {
                // Игрока рядом нет: обещание всё равно должно истечь и дать штраф.
                updatePromise(companion, companionData, null, gameTime);
            }

            updateDiary(companionData, dayTime);
        }
    }

    /**
     * Увеличивает счётчики привычек по поведению ближайшего игрока:
     * бежит -> habit_run, крадётся -> habit_sneak, почти не двигается -> habit_idle.
     *
     * @param companionData persistent data спутника
     * @param player        ближайший игрок
     */
    private void updateHabits(CompoundTag companionData, Player player)
    {
        if (player.isSprinting())
        {
            companionData.putInt("habit_run", companionData.getInt("habit_run") + 1);
        }

        if (player.isCrouching())
        {
            companionData.putInt("habit_sneak", companionData.getInt("habit_sneak") + 1);
        }

        // Длина вектора скорости в квадрате. Если она меньше 0.01 — игрок почти стоит на месте.
        double movementSqr = player.getDeltaMovement().lengthSqr();
        if (movementSqr < 0.01D)
        {
            companionData.putInt("habit_idle", companionData.getInt("habit_idle") + 1);
        }
    }

    /**
     * Ревность спутника. Раз в 40 тиков проверяем, стоит ли игрок рядом
     * с другим живым мобом (не спутником). Если да — копим тики ревности;
     * на 200 тиках спокойный спутник становится тревожным и говорит реплику.
     * Если моба рядом нет — счётчик ревности сбрасывается в 0.
     *
     * @param level         серверный мир
     * @param companion     спутник
     * @param companionData persistent data спутника
     * @param player        ближайший игрок
     * @param gameTime      текущее игровое время
     */
    private void updateJealousy(ServerLevel level, CompanionEntity companion,
                                CompoundTag companionData, Player player, long gameTime)
    {
        if (gameTime % JEALOUSY_INTERVAL != 0L)
        {
            return;
        }

        // Ищем живых мобов в радиусе 4 блоков от игрока, кроме самого спутника.
        List<Mob> otherMobs = level.getEntitiesOfClass(
                Mob.class,
                player.getBoundingBox().inflate(JEALOUSY_MOB_RADIUS),
                m -> !(m instanceof CompanionEntity) && m.isAlive()
        );

        if (otherMobs.isEmpty())
        {
            // Рядом с игроком никого нет — ревность проходит.
            companionData.putInt("jealousy_ticks", 0);
            return;
        }

        int jealousyTicks = companionData.getInt("jealousy_ticks") + 1;
        companionData.putInt("jealousy_ticks", jealousyTicks);

        if (jealousyTicks >= JEALOUSY_LIMIT && companion.getMood() == CompanionMood.CALM)
        {
            companion.setMood(CompanionMood.ANXIOUS);
            sendQueued(player, "<Спутник> Ты с ней больше, чем со мной.");
            // Сбрасываем счётчик, чтобы не срабатывало повторно после успокоения.
            companionData.putInt("jealousy_ticks", 0);
        }
    }

    /**
     * Проверка обещания вернуться. Если в persistent data спутника есть
     * promise_time > 0 и с этого момента прошло больше 12000 тиков (10 минут):
     *  - игрок в радиусе 10 блоков -> доверие +5 (с учётом дневного лимита), реплика «Ты вернулся!»;
     *  - иначе -> доверие -5 и спутник обижается.
     * После проверки обещание сбрасывается (promise_time = -1).
     *
     * @param companion     спутник
     * @param companionData persistent data спутника
     * @param player        ближайший игрок или null
     * @param gameTime      текущее игровое время
     */
    private void updatePromise(CompanionEntity companion, CompoundTag companionData,
                               Player player, long gameTime)
    {
        long promiseTime = companionData.getLong("promise_time");

        // Обещания нет (0 или -1) или время ожидания ещё не вышло — ничего не делаем.
        if (promiseTime <= 0L || gameTime - promiseTime <= PROMISE_WAIT_TICKS)
        {
            return;
        }

        boolean playerNear = player != null
                && companion.distanceToSqr(player) <= PROMISE_NEAR_RADIUS * PROMISE_NEAR_RADIUS;

        if (playerNear)
        {
            // Игрок сдержал обещание — спутник рад и немного доверяет сильнее.
            companion.addTrustCapped(5);
            sendQueued(player, "<Спутник> Ты вернулся!");
        }
        else
        {
            // Игрок не пришёл — спутник разочарован.
            companion.addTrust(-5);
            companion.setMood(CompanionMood.OFFENDED);
        }

        // Обещание обработано, больше его не ждём.
        companionData.putLong("promise_time", -1L);
    }

    /**
     * Дневник спутника. Раз в игровой день (на 1000-м тике суток) спутник
     * записывает строку о доминирующей привычке игрока, если её счётчик > 200,
     * и сбрасывает счётчики привычек. Ключ diaried_day хранит номер дня,
     * чтобы запись не повторялась каждый тик.
     *
     * @param companionData persistent data спутника
     * @param dayTime       игровое время суток (level.getDayTime())
     */
    private void updateDiary(CompoundTag companionData, long dayTime)
    {
        if (dayTime % DAY_LENGTH != DIARY_TIME_OF_DAY)
        {
            return;
        }

        long day = dayTime / DAY_LENGTH;
        if (companionData.getLong("diaried_day") == day)
        {
            return;
        }

        int run = companionData.getInt("habit_run");
        int sneak = companionData.getInt("habit_sneak");
        int idle = companionData.getInt("habit_idle");

        // Ищем самую большую привычку.
        int max = Math.max(run, Math.max(sneak, idle));
        String phrase = null;

        if (max > HABIT_THRESHOLD)
        {
            if (max == run)
            {
                phrase = "он всё время бегает";
            }
            else if (max == sneak)
            {
                phrase = "стал тише";
            }
            else
            {
                phrase = "сидит на месте";
            }
        }

        // Если какая-то привычка заметно преобладает — пишем запись в дневник.
        if (phrase != null)
        {
            companionData.putString("last_diary", "День " + day + ": " + phrase);
        }

        // Счётчики привычек начинаем считать заново для следующего дня.
        companionData.putInt("habit_run", 0);
        companionData.putInt("habit_sneak", 0);
        companionData.putInt("habit_idle", 0);
        companionData.putInt("habit_trees", 0);

        // Запоминаем, что за этот день дневник уже обновлён.
        companionData.putLong("diaried_day", day);
    }

    /**
     * Событие разрушения блока игроком. Если срублено бревно (тег LOGS),
     * увеличиваем счётчик habit_trees у ближайшего спутника (в радиусе 32 блоков).
     *
     * @param event событие разрушения блока
     */
    @SubscribeEvent
    public void onBlockBreak(BlockEvent.BreakEvent event)
    {
        BlockState state = event.getState();
        if (!state.is(BlockTags.LOGS))
        {
            return;
        }

        Player player = event.getPlayer();
        if (player == null || !(player.level() instanceof ServerLevel level))
        {
            return;
        }

        CompanionEntity companion = findNearestCompanion(level, player, PLAYER_RADIUS);
        if (companion == null)
        {
            return;
        }

        CompoundTag companionData = companion.getPersistentData();
        companionData.putInt("habit_trees", companionData.getInt("habit_trees") + 1);
    }

    /**
     * Событие чата на сервере. Если игрок написал фразу-обещание
     * («я вернусь», «подожди меня» и т.п.), ближайший спутник запоминает
     * время обещания (promise_time) и через 25 тиков отвечает «Я подожду.».
     *
     * Важные детали:
     *  - сообщения с отрицанием («не вернусь», «не приду», «не скоро», «не подожди»)
     *    игнорируются;
     *  - фразы ищутся по границам слов (чтобы «вернусь» не срабатывало внутри слова);
     *  - реакция имеет кулдаун 6000 тиков (5 минут) в persistent data спутника
     *    (ключ "promise_reply_cooldown") — спам в чате не спамит ответом и не
     *    перезаписывает promise_time слишком часто;
     *  - ответ «Я подожду.» НЕ отправляется сразу внутри события (иначе он оказался бы
     *    в чате ВЫШЕ сообщения игрока), а планируется через TickTask на +25 тиков;
     *  - реагирует только ближайший спутник, поэтому при нескольких спутниках
     *    сообщение не дублируется.
     *
     * @param event событие сообщения в чате
     */
    @SubscribeEvent
    public void onServerChat(ServerChatEvent event)
    {
        ServerPlayer player = event.getPlayer();
        if (!(player.level() instanceof ServerLevel level))
        {
            return;
        }

        // В Forge 1.20.1 getRawText() возвращает исходный текст сообщения игрока.
        String message = event.getRawText();
        if (message == null)
        {
            return;
        }

        // Приводим сообщение к нижнему регистру (локаль ROOT, чтобы не зависеть от языка ОС).
        String lower = message.toLowerCase(Locale.ROOT);

        // 1. Сначала отсекаем отрицания: «я не вернусь», «я не приду» и т.п. — не обещание.
        for (String negation : NEGATION_PHRASES)
        {
            if (lower.contains(negation))
            {
                return;
            }
        }

        // 2. Ищем фразу-обещание с учётом границ слов.
        boolean isPromise = false;
        for (String phrase : PROMISE_PHRASES)
        {
            if (containsPhraseWithWordBoundaries(lower, phrase))
            {
                isPromise = true;
                break;
            }
        }

        if (!isPromise)
        {
            return;
        }

        // 3. Реагирует только ближайший спутник (один, без дублей сообщений).
        CompanionEntity companion = findNearestCompanion(level, player, PLAYER_RADIUS);
        if (companion == null)
        {
            return;
        }

        CompoundTag companionData = companion.getPersistentData();
        long gameTime = level.getGameTime();

        // 4. Кулдаун реакции: если спутник уже отвечал последние 5 минут — игнорируем.
        long cooldownUntil = companionData.getLong("promise_reply_cooldown");
        if (gameTime < cooldownUntil)
        {
            return;
        }

        // 5. Запоминаем обещание и ставим кулдаун реакции.
        companionData.putLong("promise_time", gameTime);
        companionData.putLong("promise_reply_cooldown", gameTime + PROMISE_REPLY_COOLDOWN_TICKS);

        // 6. Ответ отправляем НЕ сразу, а через TickTask с задержкой 25 тиков,
        //    чтобы сообщение спутника шло в чате ПОСЛЕ сообщения игрока.
        ServerLevel serverLevel = player.serverLevel();
        MinecraftServer server = serverLevel.getServer();
        server.tell(new TickTask(server.getTickCount() + PROMISE_REPLY_DELAY_TICKS, () -> {
            // Ответ идёт через общую очередь чата, чтобы не слипаться с другими
            // сообщениями мода (квесты, реплики спутника, подсказки).
            ChatQueue.enqueue(player, "<Спутник> Я подожду.", false);
        }));
    }

    /**
     * Отправляет сообщение игроку через общую очередь чата (ChatQueue).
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
     * Ищет фразу в тексте так, чтобы до и после неё не было букв или цифр.
     * Это «границы слов»: например, фраза «вернусь» найдётся в «я вернусь!»,
     * но не в «вернуська» или «повернусь».
     *
     * @param text   текст в нижнем регистре
     * @param phrase искомая фраза в нижнем регистре
     * @return true, если фраза встречается как отдельные слова
     */
    private static boolean containsPhraseWithWordBoundaries(String text, String phrase)
    {
        int fromIndex = 0;

        while (true)
        {
            int index = text.indexOf(phrase, fromIndex);
            if (index < 0)
            {
                return false;
            }

            int end = index + phrase.length();

            // Символ слева: его нет (начало строки) или это не буква/цифра.
            boolean leftBoundary = index == 0 || !Character.isLetterOrDigit(text.charAt(index - 1));
            // Символ справа: его нет (конец строки) или это не буква/цифра.
            boolean rightBoundary = end >= text.length() || !Character.isLetterOrDigit(text.charAt(end));

            if (leftBoundary && rightBoundary)
            {
                return true;
            }

            // Нашли фразу внутри другого слова — ищем следующее вхождение.
            fromIndex = index + 1;
        }
    }

    /**
     * Находит ближайшего к игроку спутника в указанном радиусе.
     *
     * @param level  серверный мир
     * @param player игрок
     * @param radius радиус поиска в блоках
     * @return ближайший спутник или null, если поблизости никого нет
     */
    private CompanionEntity findNearestCompanion(ServerLevel level, Player player, double radius)
    {
        List<CompanionEntity> companions = level.getEntitiesOfClass(
                CompanionEntity.class,
                player.getBoundingBox().inflate(radius)
        );

        CompanionEntity nearest = null;
        double bestDistanceSqr = Double.MAX_VALUE;

        for (CompanionEntity companion : companions)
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
}
