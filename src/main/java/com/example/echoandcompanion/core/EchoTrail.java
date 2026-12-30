package com.example.echoandcompanion.core;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.Mth;

import java.util.UUID;

/**
 * Эхо-след — одно событие, оставленное игроком в мире.
 *
 * Это обычный POJO (объект для хранения данных): поля + геттеры/сеттеры.
 * Умеет превращаться в NBT-тег ({@link #toTag()}) и обратно ({@link #fromTag(CompoundTag)}),
 * чтобы переживать перезапуск сервера.
 */
public class EchoTrail
{
    /** Минимально возможная сила следа (след «остыл», но ещё существует). */
    public static final int MIN_STRENGTH = 0;

    /** Максимальная сила следа — такой создаётся в момент события. */
    public static final int MAX_STRENGTH = 100;

    /** Период старения в тиках: раз в 1200 тиков (1 минута) сила падает на 2. */
    public static final long DECAY_INTERVAL_TICKS = 1200L;

    // Имена ключей NBT. Храним в константах, чтобы не опечататься
    // и чтобы запись/чтение точно использовали одинаковые имена.
    private static final String TAG_EVENT = "Event";
    private static final String TAG_PLAYER_ID = "PlayerId";
    private static final String TAG_POS = "Pos";
    private static final String TAG_CREATED_AT = "CreatedAt";
    private static final String TAG_STRENGTH = "Strength";
    private static final String TAG_CONSUMED = "Consumed";
    private static final String TAG_NEXT_DECAY_AT = "nextDecayAt";

    /** Тип события, которое создало этот след. */
    private EchoEvent event;

    /** UUID игрока, который оставил след. */
    private UUID playerId;

    /** Позиция в мире (блок), где произошло событие. */
    private BlockPos pos;

    /** Игровое время (в тиках) в момент создания следа. */
    private long createdAt;

    /** Сила следа: от 0 до 100. Со временем уменьшается. */
    private int strength;

    /** Был ли след уже «поглощён» (например, спутником). Пока только хранится как флаг. */
    private boolean consumed;

    /**
     * Игровое время (в тиках), когда след должен в следующий раз потерять силу.
     * При создании равно createdAt + 1200. После каждого старения увеличивается ещё на 1200.
     *
     * Хранить именно «следующий момент старения» удобнее, чем считать остаток от деления:
     * tick() вызывается раз в 20 тиков, поэтому момент может не совпасть с gameTime точно.
     */
    private long nextDecayAt;

    /**
     * Пустой конструктор.
     * Нужен, например, если объект создаётся через отражение или сериализацию.
     * Все поля получают значения по умолчанию (null / 0 / false).
     */
    public EchoTrail()
    {
    }

    /**
     * Полный конструктор.
     *
     * @param event     тип события
     * @param playerId  UUID игрока
     * @param pos       позиция события
     * @param createdAt игровое время создания (тики)
     * @param strength  сила следа (автоматически ограничивается диапазоном 0..100)
     * @param consumed  был ли след поглощён
     */
    public EchoTrail(EchoEvent event, UUID playerId, BlockPos pos, long createdAt, int strength, boolean consumed)
    {
        this.event = event;
        this.playerId = playerId;
        this.pos = pos;
        this.createdAt = createdAt;
        // Используем сеттер, чтобы сразу применить ограничение 0..100.
        setStrength(strength);
        this.consumed = consumed;
        // Первое старение — ровно через 1200 тиков после создания следа.
        this.nextDecayAt = createdAt + DECAY_INTERVAL_TICKS;
    }

    /**
     * Удобный конструктор для только что произошедшего события:
     * сила максимальная (100), след ещё не поглощён.
     *
     * @param event     тип события
     * @param playerId  UUID игрока
     * @param pos       позиция события
     * @param createdAt игровое время создания (тики)
     */
    public EchoTrail(EchoEvent event, UUID playerId, BlockPos pos, long createdAt)
    {
        this(event, playerId, pos, createdAt, MAX_STRENGTH, false);
    }

    /**
     * Уменьшает силу следа на указанную величину.
     * Сила никогда не опускается ниже {@link #MIN_STRENGTH} (0)
     * и не поднимается выше {@link #MAX_STRENGTH} (100) — за это отвечает сеттер.
     *
     * @param amount на сколько уменьшить силу (положительное число)
     */
    public void decay(int amount)
    {
        setStrength(strength - amount);
    }

    /**
     * Упаковывает след в NBT-тег для сохранения в файл мира.
     * Minecraft умеет хранить в NBT только примитивы, строки, списки и вложенные теги,
     * поэтому UUID и BlockPos переводим в строку и long.
     *
     * @return новый тег с данными следа
     */
    public CompoundTag toTag()
    {
        CompoundTag tag = new CompoundTag();

        // enum -> строка id (например, "kill_animal")
        tag.putString(TAG_EVENT, event != null ? event.getId() : "");

        // UUID -> строка вида "xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx"
        tag.putString(TAG_PLAYER_ID, playerId != null ? playerId.toString() : "");

        // BlockPos -> одно long-число, в которое упакованы координаты X, Y, Z
        tag.putLong(TAG_POS, pos != null ? pos.asLong() : BlockPos.ZERO.asLong());

        tag.putLong(TAG_CREATED_AT, createdAt);
        tag.putInt(TAG_STRENGTH, strength);
        tag.putBoolean(TAG_CONSUMED, consumed);

        // Когда след в следующий раз должен потерять силу.
        tag.putLong(TAG_NEXT_DECAY_AT, nextDecayAt);

        return tag;
    }

    /**
     * Распаковывает след из NBT-тега.
     * Обратная операция к {@link #toTag()}.
     *
     * @param tag тег, прочитанный из файла сохранения
     * @return восстановленный след или null, если данные повреждены/несовместимы
     *         (неизвестное событие или некорректный UUID)
     */
    public static EchoTrail fromTag(CompoundTag tag)
    {
        if (tag == null)
        {
            return null;
        }

        // Строку id переводим обратно в константу enum.
        EchoEvent event = EchoEvent.byId(tag.getString(TAG_EVENT));
        if (event == null)
        {
            // Событие неизвестно (например, сохранение от другой версии мода) —
            // пропускаем такой след, чтобы не ронять загрузку мира.
            return null;
        }

        // Строку UUID переводим обратно в объект UUID.
        UUID playerId;
        try
        {
            playerId = UUID.fromString(tag.getString(TAG_PLAYER_ID));
        }
        catch (IllegalArgumentException e)
        {
            // Строка не является корректным UUID — след битый, пропускаем.
            return null;
        }

        // long -> BlockPos
        BlockPos pos = BlockPos.of(tag.getLong(TAG_POS));

        long createdAt = tag.getLong(TAG_CREATED_AT);

        // На всякий случай ограничиваем силу диапазоном 0..100:
        // файл могли отредактировать вручную.
        int strength = Mth.clamp(tag.getInt(TAG_STRENGTH), MIN_STRENGTH, MAX_STRENGTH);

        boolean consumed = tag.getBoolean(TAG_CONSUMED);

        EchoTrail trail = new EchoTrail(event, playerId, pos, createdAt, strength, consumed);

        // Читаем момент следующего старения.
        // Если ключа нет (сохранение от старой версии мода), считаем его
        // от времени создания, чтобы след не «созрел» мгновенно.
        long nextDecayAt = tag.contains(TAG_NEXT_DECAY_AT)
                ? tag.getLong(TAG_NEXT_DECAY_AT)
                : createdAt + DECAY_INTERVAL_TICKS;
        trail.setNextDecayAt(nextDecayAt);

        return trail;
    }

    // ---------------------------------------------------------------------
    // Геттеры и сеттеры
    // ---------------------------------------------------------------------

    public EchoEvent getEvent()
    {
        return event;
    }

    public void setEvent(EchoEvent event)
    {
        this.event = event;
    }

    public UUID getPlayerId()
    {
        return playerId;
    }

    public void setPlayerId(UUID playerId)
    {
        this.playerId = playerId;
    }

    public BlockPos getPos()
    {
        return pos;
    }

    public void setPos(BlockPos pos)
    {
        this.pos = pos;
    }

    public long getCreatedAt()
    {
        return createdAt;
    }

    public void setCreatedAt(long createdAt)
    {
        this.createdAt = createdAt;
    }

    public int getStrength()
    {
        return strength;
    }

    /**
     * Устанавливает силу следа с ограничением диапазона 0..100.
     *
     * @param strength новая сила следа
     */
    public void setStrength(int strength)
    {
        this.strength = Mth.clamp(strength, MIN_STRENGTH, MAX_STRENGTH);
    }

    public boolean isConsumed()
    {
        return consumed;
    }

    public void setConsumed(boolean consumed)
    {
        this.consumed = consumed;
    }

    /**
     * @return игровое время (в тиках), когда след в следующий раз потеряет силу
     */
    public long getNextDecayAt()
    {
        return nextDecayAt;
    }

    /**
     * @param nextDecayAt новое игровое время следующего старения (в тиках)
     */
    public void setNextDecayAt(long nextDecayAt)
    {
        this.nextDecayAt = nextDecayAt;
    }
}
