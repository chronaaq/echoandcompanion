package com.example.echoandcompanion.registry;

import com.example.echoandcompanion.EchoAndCompanion;
import com.example.echoandcompanion.entity.CompanionEntity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/**
 * Реестр сущностей мода «Слухи».
 *
 * DeferredRegister — это «отложенный реестр» Forge.
 * Он собирает объекты, а регистрирует их только в нужный момент,
 * когда Forge сам вызовет событие регистрации. Так безопаснее, чем
 * регистрировать вручную в конструкторе мода.
 */
public final class ModEntities
{
    /**
     * DeferredRegister для сущностей (мобов, снарядов, жителей и т.п.).
     * ForgeRegistries.ENTITY_TYPES — стандартный реестр типов сущностей Minecraft.
     * Второй аргумент — namespace, берём его из главного класса мода.
     */
    public static final DeferredRegister<EntityType<?>> ENTITIES =
            DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, EchoAndCompanion.MODID);

    /**
     * Спутник — дружелюбное существо, которое появляется рядом с игроком.
     *
     * Разбор цепочки:
     *   EntityType.Builder.of(CompanionEntity::new, MobCategory.CREATURE)
     *       — фабрика сущности (конструктор CompanionEntity) и категория «существо»;
     *   .sized(0.6f, 1.8f)      — размеры хитбокса: ширина 0.6 блока, высота 1.8 (как у игрока);
     *   .clientTrackingRange(10) — клиент видит спутника с расстояния до 10 чанков;
     *   .build("echoandcompanion:companion") — собрать тип сущности.
     *
     * RegistryObject — «обещание» объекта: сам объект появится в реестре позже,
     * а .get() в нужный момент вернёт его.
     */
    public static final RegistryObject<EntityType<CompanionEntity>> COMPANION =
            ENTITIES.register("companion", () -> EntityType.Builder
                    .of(CompanionEntity::new, MobCategory.CREATURE)
                    .sized(0.6F, 1.8F)
                    .clientTrackingRange(10)
                    .build(EchoAndCompanion.MODID + ":companion"));

    /**
     * Утилитарный класс: запрещаем создавать его экземпляры.
     */
    private ModEntities()
    {
    }

    /**
     * Подключает реестр сущностей к шине событий мода.
     * Вызывается один раз из конструктора {@link EchoAndCompanion}.
     *
     * @param eventBus шина событий мода (Mod Event Bus)
     */
    public static void register(IEventBus eventBus)
    {
        ENTITIES.register(eventBus);
    }
}
