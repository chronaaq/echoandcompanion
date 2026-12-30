package com.example.echoandcompanion.item;

import com.example.echoandcompanion.core.MysteryFragment;
import com.example.echoandcompanion.core.PlayerEchoKnowledge;
import com.example.echoandcompanion.core.Quest;
import com.example.echoandcompanion.core.QuestManager;
import com.example.echoandcompanion.entity.CompanionDialogue;
import com.example.echoandcompanion.entity.CompanionEntity;
import com.example.echoandcompanion.network.ModNetwork;
import com.example.echoandcompanion.network.OpenBookPacket;
import com.example.echoandcompanion.registry.ModEntities;
import com.example.echoandcompanion.rumor.MobRumorStorage;
import com.example.echoandcompanion.rumor.Rumor;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;

/**
 * «Книга Слухов» — предмет, который открывает игроку интерфейс книги
 * (стандартный BookViewScreen Minecraft) с постраничным текстом:
 * состояние спутника, его слухи, фрагменты тайны, подслушанное и текущая цель.
 *
 * Как устроена вёрстка:
 *  1. Сервер собирает обычный текст без цветовых кодов § — список логических строк
 *     (заголовки, пункты «• ...», пустые строки-разделители).
 *  2. Каждая логическая строка переносится по словам на короткие строки
 *     не длиннее 18 символов (столько примерно влезает в книгу для кириллицы).
 *     BookViewScreen потом сам дополнительно переносит текст по ширине, поэтому
 *     мы заранее режем строки короче — так переносы выглядят аккуратно и
 *     не возникает «двойных» кривых переносов.
 *  3. Короткие строки раскладываются по страницам: не больше 12 строк на страницу.
 *  4. Страницы уходят клиенту пакетом OpenBookPacket, клиент открывает экран книги.
 *
 * В чат при использовании книги ничего не пишется.
 */
public class EchoBookItem extends Item
{
    /** Максимальная длина строки при переносе по словам (для кириллицы ~18 символов). */
    private static final int MAX_LINE_CHARS = 18;

    /** Максимум строк на одной странице (с запасом, чтобы текст не упирался в нижний край). */
    private static final int MAX_LINES_PER_PAGE = 12;

    /** Максимум страниц в книге. */
    private static final int MAX_PAGES = 100;

    /**
     * Конструктор обязателен: Forge создаёт предмет через supplier
     * в {@code ModItems}: new EchoBookItem(new Item.Properties().stacksTo(1)).
     *
     * @param properties свойства предмета (стак 1 и т.д.)
     */
    public EchoBookItem(Properties properties)
    {
        super(properties);
    }

    /**
     * Вызывается, когда игрок использует предмет (ПКМ по воздуху).
     *
     * @param level  мир, где произошло использование
     * @param player игрок
     * @param hand   рука, в которой предмет
     * @return результат использования (успех + предмет в руке)
     */
    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand)
    {
        // На клиенте ничего не собираем: только говорим «использование удалось»,
        // чтобы рука сделала взмах. Экран книги откроется, когда придёт пакет с сервера.
        if (level.isClientSide())
        {
            return InteractionResultHolder.success(player.getItemInHand(hand));
        }

        // На сервере игрок обязан быть ServerPlayer (иначе некому отправлять пакет).
        if (!(player instanceof ServerPlayer sp))
        {
            return InteractionResultHolder.success(player.getItemInHand(hand));
        }

        // Серверный мир и список логических строк книги.
        ServerLevel serverLevel = sp.serverLevel();
        List<String> lines = new ArrayList<>();

        // --- Титул ---
        lines.add("Книга Слухов");
        lines.add("");

        // --- Спутник ---
        // getEntities(EntityType, Predicate): e -> true — фильтр «подходит любой».
        List<? extends CompanionEntity> companions =
                serverLevel.getEntities(ModEntities.COMPANION.get(), e -> true);

        if (companions.isEmpty())
        {
            lines.add("Спутника нет в мире.");
            lines.add("");
        }
        else
        {
            for (CompanionEntity companion : companions)
            {
                // Настроение — русским словом («Спокойный» и т.п.).
                lines.add("Настроение: " + CompanionDialogue.getMoodName(companion.getMood()));

                // Доверие: число и словесная оценка.
                lines.add("Доверие: " + companion.getTrust() + "/100 (" + trustWord(companion.getTrust()) + ")");

                // Голод: число и словесная оценка.
                lines.add("Голод: " + companion.getHunger() + "/100 (" + hungerWord(companion.getHunger()) + ")");

                // Статус возврата (если спутник уходил) — без цветовых кодов.
                String status = companion.getReturnStatus();
                if (status != null)
                {
                    lines.add("Статус: " + stripColorCodes(status));
                }

                lines.add("");

                // --- Слухи спутника ---
                lines.add("Слухи:");
                List<Rumor> rumors = MobRumorStorage.getRumors(companion);

                if (rumors.isEmpty())
                {
                    lines.add("Слухов пока нет.");
                }
                else
                {
                    // Биом, в котором сейчас находится спутник (один на все его слухи).
                    String biome = CompanionDialogue.getBiomeName(serverLevel, companion.blockPosition());

                    for (Rumor rumor : rumors)
                    {
                        // Название события: «убийство животного», «рубка дерева» и т.п.
                        String eventName = CompanionDialogue.getEventName(rumor.getEvent());

                        // Кто видел: сам спутник или он слышал от кого-то.
                        String witness = rumor.isDirectWitness()
                                ? "видел сам"
                                : "слышал от " + CompanionDialogue.getSourceName(rumor.getSourceType());

                        // Пример: "• убийство животного — 80%, видел сам (Равнины)"
                        lines.add("• " + eventName + " — " + rumor.getReliability()
                                + "%, " + witness + " (" + biome + ")");
                    }
                }

                lines.add("");

                // --- Дневник спутника ---
                // last_diary хранится в persistent data спутника (пишется HabitsHandler раз в день).
                String diary = companion.getPersistentData().getString("last_diary");
                if (!diary.isEmpty())
                {
                    lines.add("Дневник:");
                    lines.add(diary);
                    lines.add("");
                }

                // --- Фрагменты тайны ---
                lines.add("Фрагменты тайны: " + companion.getFragmentCount() + "/4");

                for (MysteryFragment fragment : MysteryFragment.values())
                {
                    if (companion.hasFragment(fragment))
                    {
                        lines.add("• " + fragment.getTitle() + " — открыт");
                    }
                    else
                    {
                        lines.add("• ??? — " + fragment.getHint());
                    }
                }

                lines.add("");
            }
        }

        // --- Подслушанное игроком ---
        // Если игрок ещё ничего не подслушал — блок не добавляем.
        List<String> eavesdropped = PlayerEchoKnowledge.getEavesdropped(player);
        if (!eavesdropped.isEmpty())
        {
            lines.add("Подслушанное:");
            for (String entry : eavesdropped)
            {
                lines.add("• " + entry);
            }
            lines.add("");
        }

        // --- Текущая цель ---
        Quest currentQuest = QuestManager.getCurrentQuest(player);
        if (currentQuest != null)
        {
            // Прогресс: номер текущего квеста (с 1) из общего числа квестов (Quest.values().length).
            lines.add("Прогресс: " + (currentQuest.ordinal() + 1) + "/" + Quest.values().length);
            lines.add("Текущая цель:");
            lines.add(currentQuest.getTitle());
            lines.add(currentQuest.getShortDesc());
            lines.add("Как: " + currentQuest.getHowTo());
        }
        else
        {
            lines.add("Все квесты пройдены.");
        }

        // --- Сны ---
        // DreamSleepHandler после каждого сна дописывает запись в dream_history
        // (до 5 последних снов) в формате «Категория|Текст». Показываем последние
        // три сна в виде «• [Категория] Текст сна» без цветовых кодов (§).
        ListTag dreamHistory = player.getPersistentData().getList("dream_history", Tag.TAG_STRING);
        if (!dreamHistory.isEmpty())
        {
            lines.add("");
            lines.add("Сны:");

            int from = Math.max(0, dreamHistory.size() - 3);
            for (int i = from; i < dreamHistory.size(); i++)
            {
                String entry = dreamHistory.getString(i);
                String title = "Сон";
                String text = entry;

                // Разделитель «|» отделяет категорию от текста сна.
                int separator = entry.indexOf('|');
                if (separator > 0)
                {
                    title = entry.substring(0, separator);
                    text = entry.substring(separator + 1);
                }

                lines.add("• [" + stripColorCodes(title) + "] " + stripColorCodes(text));
            }
        }
        // Если dream_history пуст — раздел «Сны:» не выводится.

        // --- Перенос строк, раскладка по страницам и отправка клиенту ---
        List<String> pages = buildPages(lines);
        ModNetwork.sendToPlayer(new OpenBookPacket(pages), sp);

        return InteractionResultHolder.success(player.getItemInHand(hand));
    }

    /**
     * Словесная оценка доверия (без цветов).
     *
     * @param trust доверие 0..100
     * @return «обижен», «тревожится», «нейтрально» или «друг»
     */
    private static String trustWord(int trust)
    {
        if (trust < 20)
        {
            return "обижен";
        }
        if (trust < 40)
        {
            return "тревожится";
        }
        if (trust < 70)
        {
            return "нейтрально";
        }
        return "друг";
    }

    /**
     * Словесная оценка голода (без цветов).
     *
     * @param hunger голод 0..100
     * @return «голоден», «проголодался» или «сыт»
     */
    private static String hungerWord(int hunger)
    {
        if (hunger < 30)
        {
            return "голоден";
        }
        if (hunger < 70)
        {
            return "проголодался";
        }
        return "сыт";
    }

    /**
     * Убирает цветовые коды Minecraft вида «§a», «§7» из строки.
     * Символ § и следующий за ним символ просто пропускаются.
     *
     * @param text исходная строка (может содержать §)
     * @return строка без цветовых кодов
     */
    private static String stripColorCodes(String text)
    {
        if (text == null)
        {
            return "";
        }

        StringBuilder result = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++)
        {
            char c = text.charAt(i);
            if (c == '§')
            {
                // Пропускаем сам § и следующий за ним код цвета/стиля.
                i++;
                continue;
            }
            result.append(c);
        }
        return result.toString();
    }

    /**
     * Аккуратно переносит строку по словам на несколько коротких строк
     * длиной не больше maxChars символов.
     *
     * Правила:
     *  - пустая строка остаётся пустой (одна пустая строка в результате);
     *  - слова не разрываются: если слово длиннее maxChars, оно остаётся целиком
     *    на отдельной строке;
     *  - на новых строках НЕ добавляются ведущие пробелы и отступы;
     *  - несколько пробелов подряд и ведущие пробелы схлопываются.
     *
     * @param text     исходная строка
     * @param maxChars максимальная длина строки (для книги — 18)
     * @return список коротких строк (минимум одна)
     */
    static List<String> wrapLine(String text, int maxChars)
    {
        List<String> result = new ArrayList<>();

        // Пустую строку оставляем пустой — она служит разделителем абзацев.
        if (text == null || text.isEmpty())
        {
            result.add("");
            return result;
        }

        // split(" ") может дать пустые элементы от нескольких пробелов подряд —
        // пропускаем их. trim() убирает ведущие и хвостовые пробелы.
        String trimmed = text.trim();
        if (trimmed.isEmpty())
        {
            result.add("");
            return result;
        }

        String[] words = trimmed.split("\\s+");
        StringBuilder current = new StringBuilder();

        for (String word : words)
        {
            if (current.length() == 0)
            {
                // Первое слово строки — без ведущих пробелов.
                // Если слово длиннее maxChars, всё равно ставим целиком (не разрываем).
                current.append(word);
            }
            else if (current.length() + 1 + word.length() <= maxChars)
            {
                // Слово помещается в текущую строку через один пробел.
                current.append(' ').append(word);
            }
            else
            {
                // Не помещается — закрываем текущую строку и начинаем новую со слова.
                result.add(current.toString());
                current.setLength(0);
                current.append(word);
            }
        }

        if (current.length() > 0)
        {
            result.add(current.toString());
        }

        return result;
    }

    /**
     * Превращает логические строки книги в список страниц:
     *  1) каждая строка переносится на короткие строки (не длиннее 18 символов);
     *  2) короткие строки раскладываются по страницам — не больше 12 строк на страницу;
     *  3) пустые первая/последняя страницы не создаются;
     *  4) страниц минимум 1 и не больше 100.
     *
     * @param lines исходные логические строки книги
     * @return список страниц (каждая страница — текст, склеенный через '\n')
     */
    static List<String> buildPages(List<String> lines)
    {
        List<String> pages = new ArrayList<>();
        List<String> pageLines = new ArrayList<>();

        for (String logicalLine : lines)
        {
            // Сначала переносим логическую строку на короткие.
            for (String shortLine : wrapLine(logicalLine, MAX_LINE_CHARS))
            {
                // На странице уже 12 строк — закрываем её и начинаем новую.
                if (pageLines.size() >= MAX_LINES_PER_PAGE)
                {
                    pages.add(String.join("\n", pageLines));
                    pageLines.clear();
                }

                // Не начинаем страницу с пустой строки (иначе вверху будет «дыра»).
                if (pageLines.isEmpty() && shortLine.isEmpty())
                {
                    continue;
                }

                pageLines.add(shortLine);
            }
        }

        // Убираем пустые строки в конце последней страницы.
        while (!pageLines.isEmpty() && pageLines.get(pageLines.size() - 1).isEmpty())
        {
            pageLines.remove(pageLines.size() - 1);
        }

        if (!pageLines.isEmpty())
        {
            pages.add(String.join("\n", pageLines));
        }

        // Минимум одна страница (книга не может быть совсем без страниц).
        if (pages.isEmpty())
        {
            pages.add("");
        }

        // Не больше 100 страниц.
        if (pages.size() > MAX_PAGES)
        {
            pages = new ArrayList<>(pages.subList(0, MAX_PAGES));
        }

        return pages;
    }
}
