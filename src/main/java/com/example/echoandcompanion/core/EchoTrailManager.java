package com.example.echoandcompanion.core;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Хранилище всех эхо-следов мира.
 *
 * Наследуется от {@link SavedData} — это штатный механизм Minecraft/Forge
 * для данных, которые привязаны к миру, автоматически сохраняются в папку мира
 * и загружаются при следующем запуске.
 *
 * Важно: данные хранятся ОДНИ на весь мир — у измерения Overworld.
 * Поэтому {@link #get(ServerLevel)} всегда возвращает один и тот же объект,
 * из какого бы измерения его ни запросили (Верхний мир, Незер, Энд).
 */
public class EchoTrailManager extends SavedData
{
    /** Имя файла/хранилища данных. Именно под этим именем Minecraft сохранит наши следы. */
    public static final String DATA_NAME = "echoandcompanion_trails";

    /** Максимум следов, которые хранятся одновременно. Самые старые вытесняются. */
    public static final int MAX_TRAILS = 500;

    /** Сколько силы теряет след за одно старение (раз в минуту). */
    private static final int DECAY_PER_MINUTE = 2;

    /** Сколько тиков живёт след: 24000 тиков = 20 минут. */
    private static final long TRAIL_LIFETIME = 24000L;

    /** Период старения в тиках: 1200 тиков = 1 минута. */
    private static final long DECAY_INTERVAL_TICKS = EchoTrail.DECAY_INTERVAL_TICKS;

    /** Имя ключа, под которым в NBT лежит список следов. */
    private static final String TAG_TRAILS = "Trails";

    /** Список всех живых следов. Порядок важен: новые добавляются в конец, старые — в начале. */
    private final List<EchoTrail> trails = new ArrayList<>();

    /**
     * Пустой конструктор. Minecraft сам создаёт новый менеджер через Supplier,
     * когда в мире ещё нет сохранённых данных.
     */
    public EchoTrailManager()
    {
    }

    /**
     * Возвращает единственный экземпляр менеджера для этого мира.
     *
     * Мы намеренно берём хранилище у Overworld, а не у переданного измерения:
     * так следы общие для всех измерений.
     *
     * @param level любой серверный мир (измерение)
     * @return менеджер эхо-следов этого мира
     */
    public static EchoTrailManager get(ServerLevel level)
    {
        // getServer() на серверном уровне гарантированно не null.
        // overworld() — это измерение Верхнего мира, его DataStorage живёт всё время работы сервера.
        ServerLevel overworld = level.getServer().overworld();

        // computeIfAbsent:
        //  - если данные уже загружены/существуют — возвращает их;
        //  - если нет — создаёт новый менеджер через EchoTrailManager::new,
        //    а при чтении с диска восстанавливает через EchoTrailManager::load.
        return overworld.getDataStorage().computeIfAbsent(
                EchoTrailManager::load,  // как читать из NBT
                EchoTrailManager::new,   // как создать с нуля
                DATA_NAME                // имя хранилища
        );
    }

    /**
     * Добавляет новый след. Если следов стало больше {@link #MAX_TRAILS},
     * самые старые (в начале списка) удаляются.
     *
     * @param trail добавляемый след
     */
    public void addTrail(EchoTrail trail)
    {
        if (trail == null)
        {
            // Защита от случайного null, чтобы не сломать сохранение.
            return;
        }

        trails.add(trail);

        // Вытесняем старые следы, пока не уложимся в лимит.
        while (trails.size() > MAX_TRAILS)
        {
            trails.remove(0);
        }

        // Сообщаем Minecraft, что данные изменились и их нужно сохранить на диск.
        setDirty(true);
    }

    /**
     * Возвращает все следы, которые находятся в пределах радиуса от точки.
     * Расстояние считается по прямой между центрами блоков (в блоках).
     *
     * @param center точка, вокруг которой ищем
     * @param radius радиус поиска в блоках
     * @return новый список подходящих следов (изменение списка не меняет хранилище)
     */
    public List<EchoTrail> getNearby(BlockPos center, double radius)
    {
        List<EchoTrail> result = new ArrayList<>();

        if (center == null || radius < 0.0)
        {
            return result;
        }

        // Сравниваем квадраты расстояний, чтобы не вычислять корень (sqrt) на каждом шаге.
        double radiusSqr = radius * radius;

        for (EchoTrail trail : trails)
        {
            if (trail.getPos() == null)
            {
                continue;
            }

            double dx = trail.getPos().getX() - center.getX();
            double dy = trail.getPos().getY() - center.getY();
            double dz = trail.getPos().getZ() - center.getZ();

            if (dx * dx + dy * dy + dz * dz <= radiusSqr)
            {
                result.add(trail);
            }
        }

        return result;
    }

    /**
     * Старение следов. Вызывать периодически (раз в 20 тиков) с текущим
     * игровым временем ({@code level.getGameTime()}).
     *
     * Почему не «каждый тик»: в Minecraft 20 тиков в секунду, и проверять
     * следы 20 раз в секунду незачем. Но из-за этого gameTime «прыгает»
     * через 20 тиков, и проверка вида {@code age % 1200 == 0} почти никогда
     * не срабатывает. Поэтому у каждого следа хранится момент следующего
     * старения — {@code nextDecayAt}: как только gameTime его достигает
     * (или перескакивает), сила уменьшается на 2, а момент переносится
     * ещё на 1200 тиков вперёд.
     *
     * Правила:
     *  - каждые 1200 тиков (1 минута) сила следа уменьшается на 2;
     *  - через 24000 тиков (20 минут) след удаляется;
     *  - след с нулевой силой удаляется сразу.
     *
     * @param gameTime текущее игровое время в тиках
     */
    public void tick(long gameTime)
    {
        // removeIf проходит по всем следам, а тех, для кого лямбда вернула true, удаляет.
        // Внутри лямбды можно менять сами объекты следов (это не меняет структуру списка).
        // Массив из одного boolean — способ запомнить из лямбды, что что-то изменилось:
        // обычную локальную переменную внутри лямбды менять нельзя.
        boolean[] decayed = {false};

        boolean removed = trails.removeIf(t ->
        {
            // Пришло время очередного старения?
            if (gameTime >= t.getNextDecayAt())
            {
                // Уменьшаем силу на 2 и переносим следующее старение на минуту вперёд.
                t.decay(DECAY_PER_MINUTE);
                t.setNextDecayAt(t.getNextDecayAt() + DECAY_INTERVAL_TICKS);
                decayed[0] = true;
            }

            // Возраст следа в тиках.
            long age = gameTime - t.getCreatedAt();

            // Удаляем, если след прожил больше 20 минут или сила упала до нуля.
            return age > TRAIL_LIFETIME || t.getStrength() <= 0;
        });

        // Если сила изменилась или следы удалились — данные нужно сохранить на диск.
        if (decayed[0] || removed)
        {
            setDirty(true);
        }
    }

    /**
     * Возвращает список всех следов только для чтения.
     * Используется отладочной командой /echo trail и будущей логикой.
     * Менять список снаружи нельзя — для добавления используйте {@link #addTrail(EchoTrail)}.
     *
     * @return неизменяемое представление списка следов (в порядке добавления)
     */
    public List<EchoTrail> getAll()
    {
        return Collections.unmodifiableList(trails);
    }

    /**
     * Сохраняет все следы в NBT-тег.
     * Вызывается Minecraft автоматически при сохранении мира.
     *
     * @param tag тег, в который нужно записать данные
     * @return тот же тег (для цепочки вызовов)
     */
    @Override
    public CompoundTag save(CompoundTag tag)
    {
        // ListTag — это список однотипных элементов NBT.
        // Каждый элемент у нас — CompoundTag одного следа.
        ListTag list = new ListTag();

        for (EchoTrail trail : trails)
        {
            if (trail != null)
            {
                list.add(trail.toTag());
            }
        }

        tag.put(TAG_TRAILS, list);
        return tag;
    }

    /**
     * Загружает менеджер из NBT-тега.
     * Статический, потому что вызывается по ссылке на метод до существования объекта.
     * Битые следы (которые не смогли прочитать) пропускаются.
     *
     * @param tag тег, прочитанный с диска
     * @return новый менеджер с заполненным списком следов
     */
    public static EchoTrailManager load(CompoundTag tag)
    {
        EchoTrailManager manager = new EchoTrailManager();

        // getList(имя, тип элемента): Tag.TAG_COMPOUND — элементы-словари (CompoundTag).
        // Если ключа нет, Minecraft вернёт пустой список — цикл просто не выполнится.
        ListTag list = tag.getList(TAG_TRAILS, Tag.TAG_COMPOUND);

        for (int i = 0; i < list.size(); i++)
        {
            EchoTrail trail = EchoTrail.fromTag(list.getCompound(i));
            if (trail != null)
            {
                manager.trails.add(trail);
            }
        }

        // Если в файле оказалось больше следов, чем разрешает лимит,
        // оставляем только самые новые (они в конце списка).
        while (manager.trails.size() > MAX_TRAILS)
        {
            manager.trails.remove(0);
        }

        return manager;
    }
}
