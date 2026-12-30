package com.example.echoandcompanion.entity;

import com.example.echoandcompanion.core.EchoEvent;
import com.example.echoandcompanion.rumor.MobRumorStorage;
import com.example.echoandcompanion.rumor.Rumor;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.player.Player;

import java.util.ArrayList;
import java.util.List;

/**
 * Генератор реплик спутника и «переводчик» технических идентификаторов
 * (настроений, событий, типов мобов, биомов) в понятный русский текст.
 *
 * Реплики собираются по шагам:
 *  1. одна фраза по текущему настроению (для CALM — иногда молчание "...");
 *  2. с шансом 70% — случайный слух из памяти спутника
 *     (от первого лица, если он сам видел, или со слов другого моба);
 *  3. если доверие совсем низкое — угроза уйти.
 *
 * Класс утилитарный: все методы статические, экземпляры не создаются.
 *
 * Методы-переводчики ({@link #getMoodName}, {@link #getEventName},
 * {@link #getSourceName}, {@link #getBiomeName}) используются и в диалогах,
 * и в книге, и при подслушивании — чтобы нигде в чате не мелькали
 * технические id вроде "kill_animal", "HAPPY" или "echoandcompanion:companion".
 */
public final class CompanionDialogue
{
    /** Шанс, что спутник расскажет какой-нибудь из своих слухов. */
    private static final double RUMOR_CHANCE = 0.7D;

    /** Шанс, что спокойный спутник просто промолчит. */
    private static final float CALM_SILENCE_CHANCE = 0.4F;

    /** Порог доверия, ниже которого спутник предупреждает, что уйдёт. */
    private static final int LOW_TRUST = 20;

    /** Шанс (5%), что спутник скажет «странную» реплику независимо от настроения. */
    private static final float STRANGE_LINE_CHANCE = 0.05F;

    /** «Странные» реплики спутника — отголоски прошлых циклов. */
    private static final String[] STRANGE_LINES = {
            "…он убил их всех…",
            "Я помню шаги. Не лица.",
            "Ты уже спрашивал это. Давно.",
            "Раньше здесь был лес. Или я путаю.",
            "Не смотри на меня так. Я не он. Наверное."
    };

    private CompanionDialogue()
    {
    }

    /**
     * Собирает список реплик спутника для игрока.
     *
     * @param companion спутник, с которым разговаривают
     * @param player    игрок (оставлен в сигнатуре для будущих реплик, зависящих от игрока)
     * @return список строк-реплик в порядке показа
     */
    public static List<String> getDialogue(CompanionEntity companion, Player player)
    {
        List<String> lines = new ArrayList<>();
        RandomSource random = companion.getRandom();

        // --- 1. Реплика по настроению ---
        CompanionMood mood = companion.getMood();
        switch (mood)
        {
            case OFFENDED:
                lines.add(pick(random,
                        "Не хочу с тобой говорить.",
                        "Отойди от меня.",
                        "Я всё знаю."));
                break;
            case ANXIOUS:
                lines.add(pick(random,
                        "Мне тревожно...",
                        "Я слышал кое-что.",
                        "Они говорят о тебе."));
                break;
            case WITHDRAWN:
                lines.add("...");
                break;
            case HAPPY:
                lines.add(pick(random,
                        "Привет! Я рад тебя видеть.",
                        "Хорошо, что ты рядом.",
                        "Пойдём куда-нибудь?"));
                break;
            case CALM:
            default:
                // Спокойный спутник в 40% случаев молчит, иначе спрашивает «Что?».
                lines.add(random.nextFloat() < CALM_SILENCE_CHANCE ? "..." : "Что?");
                break;
        }

        // --- 1.5. С шансом 5% — «странная» реплика независимо от настроения ---
        // random.nextFloat() даёт число от 0.0 до 1.0; если оно меньше 0.05 — добавляем реплику.
        if (random.nextFloat() < STRANGE_LINE_CHANCE)
        {
            lines.add(STRANGE_LINES[random.nextInt(STRANGE_LINES.length)]);
        }

        // --- 2. С шансом 70% — один случайный слух из памяти ---
        List<Rumor> rumors = MobRumorStorage.getRumors(companion);
        if (!rumors.isEmpty() && random.nextDouble() < RUMOR_CHANCE)
        {
            Rumor rumor = rumors.get(random.nextInt(rumors.size()));
            String action = describeEvent(rumor.getEvent());

            if (rumor.isDirectWitness())
            {
                // Спутник сам был свидетелем события.
                lines.add("Я сам видел, как ты " + action + ".");
            }
            else
            {
                // Спутник узнал слух от другого моба.
                // getSourceName переводит "minecraft:cow" -> "Корова",
                // "echoandcompanion:companion" -> "Спутник" и т.д.
                String source = getSourceName(rumor.getSourceType());
                lines.add("Мне сказали, " + source + " видел, как ты " + action + ".");
            }
        }

        // --- 3. Предупреждение при низком доверии ---
        if (companion.getTrust() < LOW_TRUST)
        {
            lines.add("Ещё раз — и я уйду.");
        }

        return lines;
    }

    /**
     * Переводит тип эхо-события в короткую фразу для реплики.
     *
     * @param event тип события
     * @return фраза, которая подставляется после «как ты ...»
     */
    public static String describeEvent(EchoEvent event)
    {
        if (event == null)
        {
            return "сделал что-то странное";
        }

        // switch-выражение (Java 14+): каждая ветка даёт результат,
        // все константы EchoEvent перечислены — компилятор проверит полноту.
        return switch (event)
        {
            case KILL_ANIMAL -> "убил животное";
            case KILL_MOB -> "убил кого-то";
            case KILL_VILLAGER -> "убил жителя";
            case CHOP_TREE -> "срубил дерево";
            case GIVE_FOOD -> "дал еды";
            case COMPANION_LEFT -> "остался один";
        };
    }

    /**
     * Русское название настроения для книги и других сообщений.
     *
     * @param mood настроение спутника
     * @return название на русском (никогда не null)
     */
    public static String getMoodName(CompanionMood mood)
    {
        if (mood == null)
        {
            return "Спокойный";
        }

        return switch (mood)
        {
            case CALM -> "Спокойный";
            case ANXIOUS -> "Тревожится";
            case OFFENDED -> "Обижен";
            case HAPPY -> "Счастлив";
            case WITHDRAWN -> "Замкнут";
        };
    }

    /**
     * Краткое русское название события (существительное) для книги и подслушивания.
     * Например, "убийство животного", "рубка дерева".
     *
     * @param event тип события
     * @return название на русском (никогда не null)
     */
    public static String getEventName(EchoEvent event)
    {
        if (event == null)
        {
            return "неизвестное событие";
        }

        return switch (event)
        {
            case KILL_ANIMAL -> "убийство животного";
            case KILL_MOB -> "убийство моба";
            case KILL_VILLAGER -> "убийство жителя";
            case CHOP_TREE -> "рубка дерева";
            case GIVE_FOOD -> "угощение";
            case COMPANION_LEFT -> "уход спутника";
        };
    }

    /**
     * Переводит технический id источника слуха в русское название.
     *
     * Примеры:
     *   null / ""                        -> "кто-то"
     *   "echoandcompanion:companion"     -> "Спутник"
     *   "minecraft:cow"                  -> "Корова"
     *   "minecraft:iron_golem"           -> "Iron golem" (неизвестный — без namespace, с заглавной)
     *
     * @param sourceType id типа сущности из реестра
     * @return русское название источника
     */
    public static String getSourceName(String sourceType)
    {
        // Источник неизвестен — так и пишем.
        if (sourceType == null || sourceType.isEmpty())
        {
            return "кто-то";
        }

        // Наш собственный спутник — особый случай.
        if ("echoandcompanion:companion".equals(sourceType))
        {
            return "Спутник";
        }

        // Отрезаем namespace ("minecraft:", "modid:" и т.п.), оставляя только path.
        int colon = sourceType.indexOf(':');
        String path = colon >= 0 ? sourceType.substring(colon + 1) : sourceType;

        if (path.isEmpty())
        {
            return "кто-то";
        }

        // Частые мобы — готовый перевод.
        // Для неизвестных возвращаем path без подчёркиваний с заглавной буквы.
        return switch (path)
        {
            case "cow" -> "Корова";
            case "pig" -> "Свинья";
            case "sheep" -> "Овца";
            case "chicken" -> "Курица";
            case "wolf" -> "Волк";
            case "villager" -> "Житель";
            case "horse" -> "Лошадь";
            case "rabbit" -> "Кролик";
            case "fox" -> "Лиса";
            case "bee" -> "Пчела";
            case "spider" -> "Паук";
            case "zombie" -> "Зомби";
            case "skeleton" -> "Скелет";
            case "creeper" -> "Крипер";
            case "enderman" -> "Эндермен";
            default -> capitalize(path.replace('_', ' '));
        };
    }

    /**
     * Переводит биом в точке в русское название.
     *
     * @param level серверный мир
     * @param pos   позиция, в которой узнаём биом
     * @return русское название биома; "неизвестно", если ключ биома недоступен
     */
    public static String getBiomeName(ServerLevel level, BlockPos pos)
    {
        // getBiome возвращает Holder<Biome>. unwrapKey() даёт ключ реестра (например,
        // minecraft:plains), из него берём ResourceLocation — или null, если ключа нет.
        ResourceLocation id = level.getBiome(pos)
                .unwrapKey()
                .map(key -> key.location())
                .orElse(null);

        if (id == null)
        {
            return "неизвестно";
        }

        String path = id.getPath();

        // Частые биомы — готовый перевод.
        // Для остальных подчёркивания меняем на пробелы и первую букву делаем заглавной.
        return switch (path)
        {
            case "swamp" -> "Болото";
            case "plains" -> "Равнины";
            case "forest" -> "Лес";
            case "birch_forest" -> "Берёзовый лес";
            case "taiga" -> "Тайга";
            case "desert" -> "Пустыня";
            case "savanna" -> "Саванна";
            case "snowy_plains" -> "Снежные равнины";
            case "mountains" -> "Горы";
            // В Minecraft 1.20.1 биом «горы» в реестре называется windswept_hills.
            case "windswept_hills" -> "Горы";
            case "ocean" -> "Океан";
            case "river" -> "Река";
            case "beach" -> "Пляж";
            case "jungle" -> "Джунгли";
            case "dark_forest" -> "Тёмный лес";
            default -> capitalize(path.replace('_', ' '));
        };
    }

    /**
     * Делает первую букву строки заглавной.
     * Например, "iron golem" -> "Iron golem".
     *
     * @param text исходная строка
     * @return строка с заглавной первой буквой
     */
    private static String capitalize(String text)
    {
        if (text == null || text.isEmpty())
        {
            return text == null ? "" : text;
        }
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /**
     * Выбирает случайную строку из переданных вариантов.
     *
     * @param random   источник случайных чисел
     * @param variants варианты фраз
     * @return одна из фраз
     */
    private static String pick(RandomSource random, String... variants)
    {
        return variants[random.nextInt(variants.length)];
    }
}
