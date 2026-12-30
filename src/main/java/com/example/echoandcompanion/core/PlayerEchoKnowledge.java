package com.example.echoandcompanion.core;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.player.Player;

import java.util.ArrayList;
import java.util.List;

/**
 * Знания игрока о слухах, подслушанных у мобов.
 *
 * Хранятся в persistent data игрока (Forge-тег, который сохраняется
 * вместе с данными игрока) под ключом "echo_knowledge" в виде списка строк.
 * Новые записи выглядят так: "убийство животного (Корова)" — только русский текст.
 *
 * В старых сохранениях могли остаться технические записи вида
 * "[kill_animal] от cow" или "… (от echoandcompanion:companion)".
 * При чтении такие строки отбрасываются, а очищенный список сразу
 * записывается обратно в NBT.
 *
 * Записей не больше {@link #MAX_ENTRIES}, повторы не добавляются.
 */
public final class PlayerEchoKnowledge
{
    /** Ключ в persistent data игрока. */
    private static final String KEY_KNOWLEDGE = "echo_knowledge";

    /** Максимум хранимых записей: старые вытесняются новыми. */
    public static final int MAX_ENTRIES = 32;

    /**
     * Утилитарный класс: все методы статические.
     */
    private PlayerEchoKnowledge()
    {
    }

    /**
     * Возвращает все подслушанные игроком записи.
     * Старые технические записи (начинающиеся с "[" или содержащие "echoandcompanion:")
     * в результат не попадают и заодно удаляются из NBT.
     *
     * @param player игрок
     * @return новый список строк (изменение списка не меняет данные игрока)
     */
    public static List<String> getEavesdropped(Player player)
    {
        List<String> result = new ArrayList<>();

        CompoundTag data = player.getPersistentData();
        // getList(ключ, тип): если ключа нет, вернётся пустой список.
        ListTag list = data.getList(KEY_KNOWLEDGE, Tag.TAG_STRING);

        // Флаг: встретили ли мы что-то, что нужно убрать из NBT.
        boolean needsRewrite = false;

        for (int i = 0; i < list.size(); i++)
        {
            String entry = list.getString(i);

            // Старая техническая запись — пропускаем и помечаем, что тег надо перезаписать.
            if (isTechnical(entry))
            {
                needsRewrite = true;
                continue;
            }

            result.add(entry);
        }

        // Если записей оказалось больше лимита — оставляем самые новые (в конце списка).
        while (result.size() > MAX_ENTRIES)
        {
            result.remove(0);
            needsRewrite = true;
        }

        // Нашли мусор — сразу перезаписываем тег очищенным списком,
        // чтобы в следующий раз его уже не пришлось чистить.
        if (needsRewrite)
        {
            saveEntries(player, result);
        }

        return result;
    }

    /**
     * Добавляет новую подслушанную запись.
     * Если такая запись уже есть — ничего не делает (дедупликация).
     * Технические записи (с "[" в начале или "echoandcompanion:" внутри) не добавляются.
     * Если записей стало больше {@link #MAX_ENTRIES} — самая старая забывается.
     *
     * @param player игрок
     * @param entry  текст записи, например "убийство животного (Корова)"
     */
    public static void addEavesdropped(Player player, String entry)
    {
        if (entry == null || entry.isEmpty())
        {
            return;
        }

        // Защита от случайного добавления технической строки.
        if (isTechnical(entry))
        {
            return;
        }

        List<String> entries = getEavesdropped(player);

        // Уже знаем это — второй раз не записываем.
        if (entries.contains(entry))
        {
            return;
        }

        entries.add(entry);

        // Вытесняем самые старые записи, пока не уложимся в лимит.
        while (entries.size() > MAX_ENTRIES)
        {
            entries.remove(0);
        }

        saveEntries(player, entries);
    }

    /**
     * Полностью очищает подслушанное: удаляет ключ "echo_knowledge"
     * из persistent data игрока.
     *
     * @param player игрок
     */
    public static void clearEavesdropped(Player player)
    {
        // remove убирает ключ из тега целиком — как будто записей никогда не было.
        player.getPersistentData().remove(KEY_KNOWLEDGE);
    }

    /**
     * Проверяет, является ли строка старой технической записью.
     *
     * @param entry строка из списка
     * @return true, если строка начинается с "[" или содержит "echoandcompanion:"
     */
    private static boolean isTechnical(String entry)
    {
        return entry == null
                || entry.startsWith("[")
                || entry.contains("echoandcompanion:");
    }

    /**
     * Перезаписывает список подслушанного в NBT игрока.
     *
     * @param player  игрок
     * @param entries актуальный список строк
     */
    private static void saveEntries(Player player, List<String> entries)
    {
        ListTag list = new ListTag();
        for (String value : entries)
        {
            list.add(StringTag.valueOf(value));
        }
        player.getPersistentData().put(KEY_KNOWLEDGE, list);
    }
}
