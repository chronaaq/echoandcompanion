package com.example.echoandcompanion.core;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;

/**
 * Хранилище прогресса квестовой цепочки и проверка выполнения квестов.
 *
 * Прогресс — одно число в persistent data игрока (Forge-тег, который
 * сохраняется вместе с данными игрока):
 *   "echo_quest_progress" — ordinal текущего квеста; значение
 *   Quest.values().length означает «все квесты пройдены».
 *
 * Кроме номера квеста, здесь же в persistent data лежат флаги-условия
 * и счётчики, которые выставляют обработчики событий:
 *   "q0_talked"           — игрок поговорил со Спутником (ПКМ);
 *   "quest_v2_migrated"   — миграция старых сохранений на цепочку с Q0_TALK выполнена;
 *   "q1_killed_animal"    — игрок убил животное;
 *   "q2_fed_companion"    — игрок покормил спутника;
 *   "q3_eavesdropped"     — сколько раз игрок подслушал разговор;
 *   "q4_fragments"        — сколько фрагментов тайны открыто (0..4);
 *   "q6_final_triggered"  — финальный диалог запущен;
 *   "q7_choice_made"      — финальный выбор сделан.
 *
 * Все методы работают с серверным игроком (Player с сервера), но
 * сигнатуры принимают обычный Player — так удобнее вызывать из обработчиков.
 */
public final class QuestManager
{
    /** Ключ с номером текущего квеста в persistent data игрока. */
    private static final String KEY_PROGRESS = "echo_quest_progress";

    // Ключи флагов-условий (каждый квест проверяет свой флаг).
    private static final String KEY_Q0_TALKED = "q0_talked";
    private static final String KEY_MIGRATED = "quest_v2_migrated";
    private static final String KEY_Q1_KILLED_ANIMAL = "q1_killed_animal";
    private static final String KEY_Q2_FED_COMPANION = "q2_fed_companion";
    private static final String KEY_Q3_EAVESDROPPED = "q3_eavesdropped";
    private static final String KEY_Q4_FRAGMENTS = "q4_fragments";
    private static final String KEY_Q6_FINAL_TRIGGERED = "q6_final_triggered";
    private static final String KEY_Q7_CHOICE_MADE = "q7_choice_made";

    /**
     * Утилитарный класс: только статические методы.
     */
    private QuestManager()
    {
    }

    /**
     * Возвращает текущий (невыполненный) квест игрока.
     *
     * @param player игрок
     * @return текущий квест или null, если все квесты пройдены
     */
    public static Quest getCurrentQuest(Player player)
    {
        Quest[] all = Quest.values();
        int index = player.getPersistentData().getInt(KEY_PROGRESS);

        // Номер вне диапазона (в т.ч. отрицательный в новом сохранении — getInt вернёт 0,
        // это нормально: 0 = первый квест). Если >= числа квестов — цепочка пройдена.
        if (index < 0)
        {
            index = 0;
        }
        if (index >= all.length)
        {
            return null;
        }
        return all[index];
    }

    /**
     * @param player игрок
     * @return true, если все квесты пройдены (их Quest.values().length)
     */
    public static boolean isCompleted(Player player)
    {
        return getCurrentQuest(player) == null;
    }

    /**
     * Записывает текущий квест игроку.
     *
     * @param player игрок
     * @param quest  квест, который становится текущим; null — «всё пройдено»
     */
    public static void setProgress(Player player, Quest quest)
    {
        int value = quest == null ? Quest.values().length : quest.ordinal();
        player.getPersistentData().putInt(KEY_PROGRESS, value);
    }

    /**
     * Переводит игрока на следующий квест.
     * Если текущий квест последний (или уже всё пройдено) — ставит «всё пройдено».
     *
     * @param player игрок
     */
    public static void advance(Player player)
    {
        Quest current = getCurrentQuest(player);
        if (current == null)
        {
            return;
        }
        setProgress(player, current.next());
    }

    /**
     * Проверяет, выполнено ли условие указанного квеста по флагам в persistent data.
     *
     * @param player игрок
     * @param quest  проверяемый квест
     * @return true, если условие выполнено
     */
    public static boolean conditionMet(Player player, Quest quest)
    {
        CompoundTag data = player.getPersistentData();

        return switch (quest)
        {
            case Q0_TALK -> data.getBoolean(KEY_Q0_TALKED);
            case Q1_KILL_ANIMAL -> data.getBoolean(KEY_Q1_KILLED_ANIMAL);
            case Q2_FEED_COMPANION -> data.getBoolean(KEY_Q2_FED_COMPANION);
            case Q3_EAVESDROP -> data.getInt(KEY_Q3_EAVESDROPPED) >= 1;
            case Q4_FIRST_FRAGMENT -> data.getInt(KEY_Q4_FRAGMENTS) >= 1;
            case Q5_ALL_FRAGMENTS -> data.getInt(KEY_Q4_FRAGMENTS) >= 4;
            case Q6_FINAL_DIALOGUE -> data.getBoolean(KEY_Q6_FINAL_TRIGGERED);
            case Q7_CHOOSE -> data.getBoolean(KEY_Q7_CHOICE_MADE);
        };
    }

    /**
     * Проверяет, выполнен ли текущий квест; если да — печатает поздравление,
     * переводит на следующий и сообщает новую цель.
     *
     * @param player игрок
     * @return true, если квест только что был выполнен
     */
    public static boolean checkAndAdvance(Player player)
    {
        Quest current = getCurrentQuest(player);

        // Квестов не осталось или условие ещё не выполнено — ничего не делаем.
        if (current == null || !conditionMet(player, current))
        {
            return false;
        }

        // Поздравление с выполнением текущего квеста и его текст-завершение
        // объединяем в одно сообщение, чтобы не растягивать очередь на лишний шаг.
        sendQueued(player,
                "§6✦ Квест выполнен: §e" + current.getTitle() + " §r" + current.getCompletion());

        // Переходим к следующему.
        advance(player);
        Quest next = getCurrentQuest(player);

        if (next != null)
        {
            // «Новая цель» уйдёт в чат через 1.5 сек после сообщения о выполнении.
            sendQueued(player,
                    "§7Новая цель: §f" + next.getTitle() + " §7— " + next.getHowTo());
        }
        else
        {
            sendQueued(player, "§aВсе квесты пройдены.");
        }

        return true;
    }

    /**
     * Отправляет сообщение игроку через общую очередь чата (ChatQueue),
     * чтобы квестовые сообщения не слипались с репликами спутника и слухами.
     * Для не-серверного игрока (на всякий случай) отправляет напрямую.
     *
     * @param player  игрок-получатель
     * @param message готовый текст сообщения
     */
    private static void sendQueued(Player player, String message)
    {
        if (player instanceof ServerPlayer serverPlayer)
        {
            // false — не сразу, а в порядке очереди (не чаще раза в 1.5 сек).
            ChatQueue.enqueue(serverPlayer, message, false);
        }
        else
        {
            player.sendSystemMessage(Component.literal(message));
        }
    }

    /**
     * Миграция старых сохранений при входе игрока в мир.
     *
     * В цепочку квестов в начало добавился Q0_TALK, из-за чего все старые
     * номера (ordinal) сдвинулись на 1. Чтобы старые игроки не откатились назад:
     *  - если в сохранении уже есть echo_quest_progress:
     *      * progress == 0 — оставляем как есть (игрок начнёт с Q0_TALK);
     *      * progress > 0 — считаем, что Q0 уже пройден (q0_talked = true),
     *        и сдвигаем номер прогресса на +1;
     *  - если ключа progress нет (новый игрок) — явно пишем 0 (Q0_TALK);
     *  - ставим флаг quest_v2_migrated, чтобы миграция выполнялась один раз.
     *
     * @param player игрок, вошедший в мир
     */
    public static void migrateIfNeeded(Player player)
    {
        CompoundTag data = player.getPersistentData();

        // Миграция уже выполнялась — ничего не делаем.
        if (data.getBoolean(KEY_MIGRATED))
        {
            return;
        }

        if (data.contains(KEY_PROGRESS))
        {
            int oldProgress = data.getInt(KEY_PROGRESS);

            if (oldProgress > 0)
            {
                // Старый игрок уже прошёл не только первый квест — Q0 считаем пройденным
                // и сдвигаем номер, так как Q0_TALK встал в начало enum.
                if (!data.getBoolean(KEY_Q0_TALKED))
                {
                    data.putBoolean(KEY_Q0_TALKED, true);
                }
                data.putInt(KEY_PROGRESS, oldProgress + 1);
            }
        }
        else
        {
            // Новый игрок: явно начинаем с Q0_TALK (ordinal 0).
            data.putInt(KEY_PROGRESS, 0);
        }

        data.putBoolean(KEY_MIGRATED, true);
    }

    // ---------------------------------------------------------------------
    // Маркеры событий: ставят флаг/число и сразу пытаются продвинуть квест
    // ---------------------------------------------------------------------

    /**
     * Отмечает, что игрок поговорил со Спутником (ПКМ) — условие Q0.
     *
     * @param player игрок
     */
    public static void markTalkedCompanion(Player player)
    {
        player.getPersistentData().putBoolean(KEY_Q0_TALKED, true);
        checkAndAdvance(player);
    }

    /**
     * Отмечает убийство животного игроком (условие Q1).
     *
     * @param player игрок
     */
    public static void markKilledAnimal(Player player)
    {
        player.getPersistentData().putBoolean(KEY_Q1_KILLED_ANIMAL, true);
        checkAndAdvance(player);
    }

    /**
     * Отмечает, что игрок покормил спутника (условие Q2).
     *
     * @param player игрок
     */
    public static void markFedCompanion(Player player)
    {
        player.getPersistentData().putBoolean(KEY_Q2_FED_COMPANION, true);
        checkAndAdvance(player);
    }

    /**
     * Отмечает подслушанный разговор: счётчик увеличивается на 1 (условие Q3).
     *
     * @param player игрок
     */
    public static void markEavesdropped(Player player)
    {
        CompoundTag data = player.getPersistentData();
        int count = data.getInt(KEY_Q3_EAVESDROPPED);
        data.putInt(KEY_Q3_EAVESDROPPED, count + 1);
        checkAndAdvance(player);
    }

    /**
     * Записывает, сколько фрагментов тайны открыто у спутника (условия Q4 и Q5).
     *
     * @param player        игрок
     * @param fragmentCount количество открытых фрагментов (0..4)
     */
    public static void setFragmentCount(Player player, int fragmentCount)
    {
        player.getPersistentData().putInt(KEY_Q4_FRAGMENTS, fragmentCount);
        checkAndAdvance(player);
    }

    /**
     * Отмечает запуск финального диалога (условие Q6).
     *
     * @param player игрок
     */
    public static void markFinalTriggered(Player player)
    {
        player.getPersistentData().putBoolean(KEY_Q6_FINAL_TRIGGERED, true);
        checkAndAdvance(player);
    }

    /**
     * Отмечает сделанный финальный выбор (условие Q7).
     *
     * @param player игрок
     */
    public static void markChoiceMade(Player player)
    {
        player.getPersistentData().putBoolean(KEY_Q7_CHOICE_MADE, true);
        checkAndAdvance(player);
    }
}
