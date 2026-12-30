package com.example.echoandcompanion.core;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * Состояние механики записок в мире.
 *
 * Наследуется от {@link SavedData} — штатный способ Minecraft/Forge хранить
 * данные, привязанные к миру: они автоматически сохраняются на диск вместе
 * с миром и загружаются при следующем запуске.
 *
 * Здесь хранится только одно число — последний игровой день (dayTime / 24000),
 * в который мод пытался заспавнить записку. Это защищает от повторных попыток
 * в один и тот же день и переживает перезапуск сервера.
 *
 * Данные общие на весь мир: {@link #get(ServerLevel)} всегда берёт хранилище
 * у Верхнего мира (Overworld), из какого бы измерения его ни вызвали.
 */
public class NotesState extends SavedData
{
    /** Имя файла/хранилища данных в папке мира. */
    public static final String DATA_NAME = "echoandcompanion_notes_state";

    /** Ключ NBT, под которым сохраняется последний день записки. */
    private static final String TAG_LAST_NOTE_DAY = "lastNoteDay";

    /** Последний игровой день попытки спавна записки. -1 — попыток ещё не было. */
    private long lastNoteDay = -1L;

    /**
     * Пустой конструктор: Minecraft вызывает его через Supplier, когда
     * сохранённых данных ещё нет.
     */
    public NotesState()
    {
    }

    /**
     * Возвращает единственный экземпляр состояния записок для этого мира.
     *
     * @param level любой серверный мир (измерение)
     * @return состояние записок этого мира
     */
    public static NotesState get(ServerLevel level)
    {
        // Данные храним в Overworld, чтобы они были общими для всех измерений.
        ServerLevel overworld = level.getServer().overworld();

        // computeIfAbsent: берёт существующие данные или создаёт/загружает их.
        return overworld.getDataStorage().computeIfAbsent(
                NotesState::load,  // чтение из NBT
                NotesState::new,   // создание с нуля
                DATA_NAME          // имя хранилища
        );
    }

    /**
     * @return последний игровой день попытки спавна записки (-1 — ещё не пытались)
     */
    public long getLastNoteDay()
    {
        return lastNoteDay;
    }

    /**
     * Запоминает день попытки спавна записки и помечает данные для сохранения.
     *
     * @param day игровой день (dayTime / 24000)
     */
    public void setLastNoteDay(long day)
    {
        this.lastNoteDay = day;
        // setDirty(true) говорит Minecraft: данные изменились, надо сохранить на диск.
        this.setDirty(true);
    }

    /**
     * Сохраняет состояние в NBT-тег. Вызывается Minecraft автоматически.
     *
     * @param tag тег для записи
     * @return тот же тег
     */
    @Override
    public CompoundTag save(CompoundTag tag)
    {
        tag.putLong(TAG_LAST_NOTE_DAY, lastNoteDay);
        return tag;
    }

    /**
     * Загружает состояние из NBT-тега.
     *
     * @param tag прочитанный с диска тег
     * @return новое состояние
     */
    public static NotesState load(CompoundTag tag)
    {
        NotesState state = new NotesState();

        // Если ключа нет (старый мир/первый запуск) — оставляем -1.
        if (tag.contains(TAG_LAST_NOTE_DAY))
        {
            state.lastNoteDay = tag.getLong(TAG_LAST_NOTE_DAY);
        }

        return state;
    }
}
