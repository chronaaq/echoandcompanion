package com.example.echoandcompanion.client;

import com.example.echoandcompanion.EchoAndCompanion;
import com.example.echoandcompanion.registry.ModEntities;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Клиентская настройка мода.
 *
 * Аннотация @Mod.EventBusSubscriber автоматически регистрирует этот класс
 * на нужной шине событий — вручную вызывать register() не нужно.
 *   modid = EchoAndCompanion.MODID — для какого мода;
 *   bus = Mod.EventBusSubscriber.Bus.MOD — шина событий мода (события загрузки/настройки);
 *   value = Dist.CLIENT — класс существует и загружается только на клиенте,
 *           на выделенном сервере его вообще не будет (там нет рендереров).
 */
@Mod.EventBusSubscriber(
        modid = EchoAndCompanion.MODID,
        bus = Mod.EventBusSubscriber.Bus.MOD,
        value = Dist.CLIENT
)
public class ClientSetup
{
    /**
     * Событие регистрации рендереров сущностей.
     * Здесь мы говорим Minecraft: «сущность типа COMPANION рисуй с помощью CompanionRenderer».
     *
     * @param event событие регистрации рендереров
     */
    @SubscribeEvent
    public static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event)
    {
        // CompanionRenderer::new — ссылка на конструктор:
        // Minecraft сам вызовет new CompanionRenderer(context), когда ему понадобится рендерер.
        event.registerEntityRenderer(ModEntities.COMPANION.get(), CompanionRenderer::new);
    }
}
