package com.example.echoandcompanion.rumor;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.Mob;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Хранилище слухов у отдельного моба.
 *
 * Где храним: в «постоянных данных» сущности Forge — {@code mob.getPersistentData()}.
 * Это обычный CompoundTag, привязанный к конкретному мобу: он автоматически
 * сохраняется вместе с миром и загружается обратно. Поэтому слухи переживают
 * перезапуск сервера и выгрузку чанков.
 *
 * Под одним ключом "echo_rumors" лежит список NBT-тегов слухов.
 * Больше {@link #MAX_RUMORS} слухов один моб не запоминает.
 */
public final class MobRumorStorage
{
    /** Ключ в persistent data моба, под которым лежит список слухов. */
    private static final String KEY_RUMORS = "echo_rumors";

    /** Максимум слухов на одного моба. */
    public static final int MAX_RUMORS = 8;

    /** Сколько игровых тиков проходит между вызовами tick() (из CompanionTickHandler). */
    private static final int AGE_STEP_TICKS = 20;

    /**
     * Утилитарный класс: создавать экземпляры не нужно, все методы статические.
     */
    private MobRumorStorage()
    {
    }

    /**
     * Читает все слухи моба из его persistent data.
     * Битые записи пропускаются.
     *
     * @param mob моб, чьи слухи читаем
     * @return новый список слухов (изменение списка НЕ меняет данные моба —
     *         для записи используйте {@link #setRumors(Mob, List)})
     */
    public static List<Rumor> getRumors(Mob mob)
    {
        List<Rumor> result = new ArrayList<>();

        CompoundTag data = mob.getPersistentData();
        // getList(ключ, тип): если ключа нет, вернётся пустой список.
        ListTag list = data.getList(KEY_RUMORS, Tag.TAG_COMPOUND);

        for (int i = 0; i < list.size(); i++)
        {
            Rumor rumor = Rumor.fromTag(list.getCompound(i));
            if (rumor != null)
            {
                result.add(rumor);
            }
        }

        return result;
    }

    /**
     * Полностью перезаписывает слухи моба.
     * Если передать больше {@link #MAX_RUMORS} слухов, сохранятся последние
     * (самые новые в порядке списка), а лишние старые отбрасываются.
     *
     * @param mob    моб
     * @param rumors новый список слухов
     */
    public static void setRumors(Mob mob, List<Rumor> rumors)
    {
        ListTag list = new ListTag();

        if (rumors != null && !rumors.isEmpty())
        {
            // Если слухов слишком много, берём только «хвост» списка.
            int fromIndex = Math.max(0, rumors.size() - MAX_RUMORS);
            for (int i = fromIndex; i < rumors.size(); i++)
            {
                Rumor rumor = rumors.get(i);
                if (rumor != null)
                {
                    list.add(rumor.toTag());
                }
            }
        }

        // persistentData() — «живой» тег сущности: put сразу меняет данные моба.
        mob.getPersistentData().put(KEY_RUMORS, list);
    }

    /**
     * Добавляет один слух мобу. Если слухов стало больше {@link #MAX_RUMORS},
     * самый старый (первый в списке) забывается.
     *
     * @param mob   моб
     * @param rumor добавляемый слух
     */
    public static void addRumor(Mob mob, Rumor rumor)
    {
        if (rumor == null)
        {
            return;
        }

        List<Rumor> rumors = getRumors(mob);
        rumors.add(rumor);

        // Вытесняем старые слухи, пока не уложимся в лимит.
        while (rumors.size() > MAX_RUMORS)
        {
            rumors.remove(0);
        }

        setRumors(mob, rumors);
    }

    /**
     * Обновление слухов одного моба: старение и забывание.
     * Вызывать периодически (например, раз в секунду) для мобов рядом с игроками.
     *
     * @param mob моб
     */
    public static void tick(Mob mob)
    {
        List<Rumor> rumors = getRumors(mob);
        if (rumors.isEmpty())
        {
            // Слухов нет — не тратим время на запись NBT.
            return;
        }

        // tick() вызывается раз в 20 игровых тиков (см. CompanionTickHandler),
        // поэтому возраст храним в настоящих игровых тиках: +20 за вызов.
        // Так сравнения возраста с конфигами (rumorDecayDays * 24000, rumorMaxAge)
        // работают в одних единицах — тиках.
        //
        // Забывание старых слухов (по возрасту и надёжности) делает RumorForgetHandler
        // раз в игровой день; здесь только стареем и убираем явно испорченные слухи.
        //
        // ВАЖНО: по возрасту здесь НИЧЕГО не удаляется — слух живёт, пока age <= 24000
        // (на самом деле пока его не забудет RumorForgetHandler), и даже старше
        // 24000 тиков он остаётся, если надёжность ещё положительная.
        Iterator<Rumor> iterator = rumors.iterator();
        while (iterator.hasNext())
        {
            Rumor rumor = iterator.next();
            rumor.setAge(rumor.getAge() + AGE_STEP_TICKS);
            // Убираем только слухи с нулевой/отрицательной надёжностью —
            // полностью «испорченные», которые всё равно ни на что не влияют.
            if (rumor.getReliability() <= 0)
            {
                iterator.remove();
            }
        }

        setRumors(mob, rumors);
    }
}
