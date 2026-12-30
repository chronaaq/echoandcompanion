package com.example.echoandcompanion.registry;

import com.example.echoandcompanion.EchoAndCompanion;
import com.example.echoandcompanion.item.EchoBookItem;
import net.minecraft.world.item.Item;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/**
 * Реестр предметов мода «Слухи».
 *
 * Устроен так же, как {@link ModEntities}: DeferredRegister накапливает
 * предметы, а Forge регистрирует их в правильный момент загрузки игры.
 */
public final class ModItems
{
    /**
     * DeferredRegister для предметов.
     * ForgeRegistries.ITEMS — стандартный реестр предметов Minecraft.
     */
    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, EchoAndCompanion.MODID);

    /**
     * «Книга Слухов» — предмет, открывающий сводку о спутнике и подслушанных слухах.
     *
     * stacksTo(1) — книга не стакается: в одном слоте только одна штука.
     * Экземпляр класса EchoBookItem описывает поведение при использовании (ПКМ).
     */
    public static final RegistryObject<Item> ECHO_BOOK =
            ITEMS.register("echo_book", () -> new EchoBookItem(new Item.Properties().stacksTo(1)));

    /**
     * Утилитарный класс: запрещаем создавать его экземпляры.
     */
    private ModItems()
    {
    }

    /**
     * Подключает реестр предметов к шине событий мода.
     * Вызывается один раз из конструктора {@link EchoAndCompanion}.
     *
     * @param eventBus шина событий мода (Mod Event Bus)
     */
    public static void register(IEventBus eventBus)
    {
        ITEMS.register(eventBus);
    }
}
