package com.example.echoandcompanion;

import com.example.echoandcompanion.config.EchoConfig;
import com.example.echoandcompanion.entity.CompanionEntity;
import com.example.echoandcompanion.event.CompanionTickHandler;
import com.example.echoandcompanion.event.DreamSleepHandler;
import com.example.echoandcompanion.event.EavesdropHandler;
import com.example.echoandcompanion.event.HabitsHandler;
import com.example.echoandcompanion.event.MobReactionHandler;
import com.example.echoandcompanion.event.MoodEffectsHandler;
import com.example.echoandcompanion.event.PlayerActionHandler;
import com.example.echoandcompanion.event.RumorForgetHandler;
import com.example.echoandcompanion.event.StoryHandler;
import com.example.echoandcompanion.event.WorldNotesHandler;
import com.example.echoandcompanion.network.ModNetwork;
import com.example.echoandcompanion.registry.ModCommands;
import com.example.echoandcompanion.registry.ModEntities;
import com.example.echoandcompanion.registry.ModItems;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/**
 * Главный класс мода «Слухи» (echoandcompanion).
 *
 * Аннотация @Mod говорит Forge: «это точка входа мода».
 * Значение MODID должно совпадать с modId в META-INF/mods.toml,
 * иначе Forge не найдёт главный класс и мод не загрузится.
 */
@Mod(EchoAndCompanion.MODID)
public class EchoAndCompanion
{
    /**
     * Уникальный идентификатор мода.
     * Используется как namespace для всех ресурсов (блоков, предметов, сущностей)
     * и как имя мода в реестрах Forge.
     */
    public static final String MODID = "echoandcompanion";

    /**
     * Конструктор вызывается Forge при загрузке мода (на этапе загрузки классов).
     * Здесь мы только подключаем конфиг и реестры к шине событий мода
     * и регистрируем обработчики игровых событий.
     */
    public EchoAndCompanion()
    {
        // 1. Конфиг — самым первым: Forge должен создать/прочитать toml-файл
        //    ещё до того, как начнётся игровая логика.
        EchoConfig.register();

        // Получаем шину событий мода: через неё Forge сообщает моду о событиях
        // (регистрация предметов, блоков, сущностей, настройка и т.д.).
        // Сетевой канал мода: регистрируем пакеты (OpenBookPacket) до начала игры.
        ModNetwork.register();

        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();

        // Подключаем реестры сущностей и предметов.
        ModEntities.register(modEventBus);
        ModItems.register(modEventBus);

        // Слушатель события создания атрибутов сущностей: когда Forge спросит,
        // какие атрибуты у сущностей мода, мы отдадим шаблон для спутника
        // (здоровье 30, скорость 0.28, дальность следования 32).
        modEventBus.addListener(this::onEntityAttributes);

        // MinecraftForge.EVENT_BUS — это шина игровых событий (то, что происходит в мире:
        // смерть существ, разрушение блоков, тики и т.п.).
        // Регистрируем на ней обработчики. Каждый new ...Handler() — отдельный
        // экземпляр, чтобы Forge мог вызывать его @SubscribeEvent-методы.

        // Действия игрока: эхо-следы, спавн спутника, выдача книги, кормление/разговор/финал.
        MinecraftForge.EVENT_BUS.register(new PlayerActionHandler());

        // Команды /echo и /companion (регистрируются при RegisterCommandsEvent).
        MinecraftForge.EVENT_BUS.register(new ModCommands());

        // Тик мира: старение следов, старение и распространение слухов.
        MinecraftForge.EVENT_BUS.register(new CompanionTickHandler());

        // Подслушивание разговоров мобов рядом с игроком.
        MinecraftForge.EVENT_BUS.register(new EavesdropHandler());

        // Реакция мобов на игрока с плохой репутацией (паника, рычание).
        MinecraftForge.EVENT_BUS.register(new MobReactionHandler());

        // Забывание старых слухов (раз в игровой день).
        MinecraftForge.EVENT_BUS.register(new RumorForgetHandler());

        // Имя над головой спутника, частицы при смене настроения (раз в секунду).
        MinecraftForge.EVENT_BUS.register(new MoodEffectsHandler());

        // --- Сюжетный слой (этап 8) ---

        // Привычки игрока, ревность, обещания и дневник спутника.
        MinecraftForge.EVENT_BUS.register(new HabitsHandler());

        // Сны при засыпании в кровати рядом со спутником.
        MinecraftForge.EVENT_BUS.register(new DreamSleepHandler());

        // Записки-«призраки» в мире раз в 5 игровых дней.
        MinecraftForge.EVENT_BUS.register(new WorldNotesHandler());

        // Мобы с именем Previous_Player и старые базы в пещерах.
        MinecraftForge.EVENT_BUS.register(new StoryHandler());
    }

    /**
     * Вызывается Forge, когда нужно создать таблицу атрибутов для сущностей.
     * Без этой регистрации спутник при создании упал бы с ошибкой
     * «Entity has no attributes / Supplier not registered».
     *
     * @param event событие создания атрибутов
     */
    private void onEntityAttributes(EntityAttributeCreationEvent event)
    {
        // createAttributes() возвращает Builder атрибутов,
        // build() превращает его в готовый AttributeSupplier.
        event.put(ModEntities.COMPANION.get(), CompanionEntity.createAttributes().build());
    }
}
