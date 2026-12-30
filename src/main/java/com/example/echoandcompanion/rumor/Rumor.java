package com.example.echoandcompanion.rumor;

import com.example.echoandcompanion.core.EchoEvent;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.util.Mth;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Слух — то, что моб «знает» об эхо-событии и может передать другим мобам.
 *
 * В отличие от эхо-следа (который лежит в мире и просто стареет),
 * слух живёт в памяти конкретного моба (см. {@link MobRumorStorage}),
 * имеет надёжность, возраст и может быть подавлен или опровергнут.
 *
 * Это обычный POJO: поля + геттеры/сеттеры и сохранение в NBT.
 */
public class Rumor
{
    /** Минимальная надёжность слуха. */
    public static final int MIN_RELIABILITY = 0;

    /** Максимальная надёжность слуха. */
    public static final int MAX_RELIABILITY = 100;

    /** На сколько падает надёжность при передаче, если свидетелей нет. */
    private static final int TRANSFER_PENALTY_NO_WITNESSES = 15;

    /** На сколько падает надёжность при передаче, если свидетели есть. */
    private static final int TRANSFER_PENALTY_WITH_WITNESSES = 5;

    // Имена ключей NBT — в константах, чтобы запись и чтение не разошлись.
    private static final String TAG_EVENT = "Event";
    private static final String TAG_PLAYER_ID = "PlayerId";
    private static final String TAG_SOURCE_MOB = "SourceMob";
    private static final String TAG_SOURCE_TYPE = "SourceType";
    private static final String TAG_RELIABILITY = "Reliability";
    private static final String TAG_AGE = "Age";
    private static final String TAG_DIRECT_WITNESS = "DirectWitness";
    private static final String TAG_SUPPRESSED_UNTIL = "SuppressedUntil";
    private static final String TAG_DENIED = "Denied";
    private static final String TAG_WITNESSES = "Witnesses";

    /** Тип эхо-события, о котором слух. */
    private EchoEvent event;

    /** UUID игрока, чьё действие породило слух. */
    private UUID playerId;

    /** UUID моба — первоисточника слуха (кто узнал/передал его первым). */
    private UUID sourceMob;

    /** Тип (сущности) источника, например "minecraft:cow". Строкой, чтобы не тянуть реестр. */
    private String sourceType;

    /** Надёжность слуха: 0..100. При каждой передаче уменьшается. */
    private int reliability;

    /** Возраст слуха в тиках (увеличивается в tick()). */
    private int age;

    /** true, если моб сам был свидетелем события, а не услышал его от другого. */
    private boolean directWitness;

    /** До какого игрового времени (в тиках) слух подавлен. По умолчанию -1 — не подавлен. */
    private long suppressedUntil = -1L;

    /** true, если слух опровергнут (например, игрок как-то его опроверг). */
    private boolean denied;

    /** UUID свидетелей, подтверждающих слух. */
    private final List<UUID> witnesses = new ArrayList<>();

    /**
     * Основной конструктор.
     *
     * @param event         тип события
     * @param playerId      UUID игрока
     * @param sourceMob     UUID моба-источника
     * @param sourceType    строковый тип моба-источника
     * @param reliability   начальная надёжность (ограничивается 0..100)
     * @param directWitness был ли моб прямым свидетелем события
     */
    public Rumor(EchoEvent event, UUID playerId, UUID sourceMob, String sourceType, int reliability, boolean directWitness)
    {
        this.event = event;
        this.playerId = playerId;
        this.sourceMob = sourceMob;
        this.sourceType = sourceType;
        setReliability(reliability);
        this.directWitness = directWitness;
        // age = 0 — новый слух только что появился.
        // suppressedUntil = -1, denied = false, witnesses пуст — значения по умолчанию.
    }

    /**
     * Создаёт копию слуха для передачи другому мобу.
     *
     * Что меняется:
     *  - источником становится новый моб ({@code newSource});
     *  - {@code directWitness} становится false — получатель сам событие не видел;
     *  - надёжность падает: на 15, если свидетелей нет, и на 5, если они есть;
     *    ниже 0 не опускается.
     *
     * Остальное (событие, игрок, тип источника, возраст, подавление, опровержение,
     * список свидетелей) копируется как есть. Список свидетелей копируем в новый
     * ArrayList, чтобы копия и оригинал не делили один и тот же список.
     *
     * @param newSource UUID моба, который получает слух
     * @return новая независимая копия слуха
     */
    public Rumor copyForTransfer(UUID newSource)
    {
        int penalty = witnesses.isEmpty()
                ? TRANSFER_PENALTY_NO_WITNESSES
                : TRANSFER_PENALTY_WITH_WITNESSES;
        int newReliability = Math.max(MIN_RELIABILITY, reliability - penalty);

        Rumor copy = new Rumor(event, playerId, newSource, sourceType, newReliability, false);
        copy.age = this.age;
        copy.suppressedUntil = this.suppressedUntil;
        copy.denied = this.denied;
        copy.witnesses.addAll(this.witnesses);
        return copy;
    }

    /**
     * Взросление слуха: вызывается при периодическом обновлении мобов.
     * Пока просто увеличивает возраст на 1 тик.
     */
    public void tick()
    {
        age++;
    }

    /**
     * Уменьшает надёжность слуха на указанную величину.
     * Надёжность всегда остаётся в диапазоне 0..100.
     *
     * @param amount на сколько уменьшить надёжность
     */
    public void decayReliability(int amount)
    {
        setReliability(reliability - amount);
    }

    /**
     * Проверяет, подавлен ли слух в данный момент.
     *
     * @param now текущее игровое время в тиках
     * @return true, если слух подавлен до момента, который ещё не наступил
     */
    public boolean isSuppressed(long now)
    {
        // По умолчанию suppressedUntil = -1, а now всегда >= 0,
        // поэтому неподавленный слух всегда вернёт false.
        return now < suppressedUntil;
    }

    /**
     * Устанавливает момент (игровое время в тиках), до которого слух подавлен.
     * Чтобы снять подавление, передайте значение меньше текущего времени (например, -1).
     *
     * @param suppressedUntil игровое время окончания подавления
     */
    public void setSuppressedUntil(long suppressedUntil)
    {
        this.suppressedUntil = suppressedUntil;
    }

    /**
     * @param denied true — слух опровергнут и не должен распространяться
     */
    public void setDenied(boolean denied)
    {
        this.denied = denied;
    }

    /**
     * @param directWitness true — моб сам был свидетелем события
     */
    public void setDirectWitness(boolean directWitness)
    {
        this.directWitness = directWitness;
    }

    /**
     * Упаковывает слух в NBT-тег. Сохраняются ВСЕ поля, включая suppressedUntil,
     * denied и список свидетелей.
     *
     * @return новый тег с данными слуха
     */
    public CompoundTag toTag()
    {
        CompoundTag tag = new CompoundTag();

        tag.putString(TAG_EVENT, event != null ? event.getId() : "");
        tag.putString(TAG_PLAYER_ID, playerId != null ? playerId.toString() : "");
        tag.putString(TAG_SOURCE_MOB, sourceMob != null ? sourceMob.toString() : "");
        tag.putString(TAG_SOURCE_TYPE, sourceType != null ? sourceType : "");
        tag.putInt(TAG_RELIABILITY, reliability);
        tag.putInt(TAG_AGE, age);
        tag.putBoolean(TAG_DIRECT_WITNESS, directWitness);
        tag.putLong(TAG_SUPPRESSED_UNTIL, suppressedUntil);
        tag.putBoolean(TAG_DENIED, denied);

        // Список UUID свидетелей: каждый UUID — отдельная строка NBT.
        ListTag witnessesTag = new ListTag();
        for (UUID witness : witnesses)
        {
            if (witness != null)
            {
                witnessesTag.add(StringTag.valueOf(witness.toString()));
            }
        }
        tag.put(TAG_WITNESSES, witnessesTag);

        return tag;
    }

    /**
     * Распаковывает слух из NBT-тега.
     *
     * @param tag тег из хранилища моба
     * @return восстановленный слух или null, если данные битые
     *         (неизвестное событие, отсутствует/некорректен UUID игрока или источника)
     */
    public static Rumor fromTag(CompoundTag tag)
    {
        if (tag == null)
        {
            return null;
        }

        EchoEvent event = EchoEvent.byId(tag.getString(TAG_EVENT));
        if (event == null)
        {
            return null;
        }

        UUID playerId = parseUuid(tag.getString(TAG_PLAYER_ID));
        UUID sourceMob = parseUuid(tag.getString(TAG_SOURCE_MOB));
        if (playerId == null || sourceMob == null)
        {
            return null;
        }

        String sourceType = tag.getString(TAG_SOURCE_TYPE);
        int reliability = Mth.clamp(tag.getInt(TAG_RELIABILITY), MIN_RELIABILITY, MAX_RELIABILITY);
        boolean directWitness = tag.getBoolean(TAG_DIRECT_WITNESS);

        Rumor rumor = new Rumor(event, playerId, sourceMob, sourceType, reliability, directWitness);

        // Остальные поля, которые не входят в основной конструктор.
        rumor.age = Math.max(0, tag.getInt(TAG_AGE));
        rumor.suppressedUntil = tag.contains(TAG_SUPPRESSED_UNTIL) ? tag.getLong(TAG_SUPPRESSED_UNTIL) : -1L;
        rumor.denied = tag.getBoolean(TAG_DENIED);

        ListTag witnessesTag = tag.getList(TAG_WITNESSES, Tag.TAG_STRING);
        for (int i = 0; i < witnessesTag.size(); i++)
        {
            UUID witness = parseUuid(witnessesTag.getString(i));
            if (witness != null)
            {
                rumor.witnesses.add(witness);
            }
        }

        return rumor;
    }

    /**
     * Вспомогательный метод: строка -> UUID.
     *
     * @param value строка с UUID или пустая строка
     * @return UUID или null, если строка пустая/некорректная
     */
    private static UUID parseUuid(String value)
    {
        if (value == null || value.isEmpty())
        {
            return null;
        }
        try
        {
            return UUID.fromString(value);
        }
        catch (IllegalArgumentException e)
        {
            return null;
        }
    }

    // ---------------------------------------------------------------------
    // Геттеры
    // ---------------------------------------------------------------------

    public EchoEvent getEvent()
    {
        return event;
    }

    public UUID getPlayerId()
    {
        return playerId;
    }

    public UUID getSourceMob()
    {
        return sourceMob;
    }

    public String getSourceType()
    {
        return sourceType;
    }

    public int getReliability()
    {
        return reliability;
    }

    public int getAge()
    {
        return age;
    }

    public boolean isDirectWitness()
    {
        return directWitness;
    }

    public long getSuppressedUntil()
    {
        return suppressedUntil;
    }

    public boolean isDenied()
    {
        return denied;
    }

    /**
     * @return список UUID свидетелей только для чтения
     */
    public List<UUID> getWitnesses()
    {
        return Collections.unmodifiableList(witnesses);
    }

    // ---------------------------------------------------------------------
    // Сеттеры (для полей, которые меняются извне)
    // ---------------------------------------------------------------------

    /**
     * Устанавливает надёжность с ограничением диапазона 0..100.
     *
     * @param reliability новая надёжность
     */
    public void setReliability(int reliability)
    {
        this.reliability = Mth.clamp(reliability, MIN_RELIABILITY, MAX_RELIABILITY);
    }

    /**
     * @param age новый возраст слуха в тиках
     */
    public void setAge(int age)
    {
        this.age = age;
    }
}
