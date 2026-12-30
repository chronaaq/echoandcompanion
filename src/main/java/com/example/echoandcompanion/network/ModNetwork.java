package com.example.echoandcompanion.network;

import com.example.echoandcompanion.EchoAndCompanion;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

/**
 * Сетевой канал мода «Слухи».
 *
 * Minecraft работает как клиент и сервер одновременно (в одиночной игре — два
 * потока в одном процессе, на сервере — разные машины). Чтобы открыть игроку
 * интерфейс книги, сервер отправляет клиенту пакет OpenBookPacket по этому каналу.
 *
 * SimpleChannel — штатная обёртка Forge над сетевыми пакетами:
 *  - named(...) задаёт имя канала (namespace:path);
 *  - networkProtocolVersion(...) — версия протокола; если у клиента и сервера
 *    версии не совпадают, Forge не пустит игрока на сервер;
 *  - messageBuilder(...) описывает пакет: как его записать в байты (encoder),
 *    как прочитать (decoder) и кто обрабатывает (consumerMainThread).
 *
 * Канал нужно создать до того, как мод начнёт отправлять пакеты, поэтому
 * register() вызывается в конструкторе главного класса мода.
 */
public final class ModNetwork
{
    /** Версия протокола канала. Меняем, если формат пакетов несовместимо изменился. */
    private static final String PROTOCOL_VERSION = "1";

    /**
     * Единственный канал мода.
     * ResourceLocation("echoandcompanion", "main") — имя "echoandcompanion:main".
     */
    public static final SimpleChannel CHANNEL = NetworkRegistry.ChannelBuilder
            .named(new ResourceLocation(EchoAndCompanion.MODID, "main"))
            .networkProtocolVersion(() -> PROTOCOL_VERSION)
            // Принимаем только клиентов/серверы с той же версией протокола.
            .clientAcceptedVersions(PROTOCOL_VERSION::equals)
            .serverAcceptedVersions(PROTOCOL_VERSION::equals)
            .simpleChannel();

    /** Следующий свободный числовой id пакета (каждый пакет должен иметь свой). */
    private static int nextPacketId = 0;

    /**
     * Утилитарный класс: только статические методы.
     */
    private ModNetwork()
    {
    }

    /**
     * Регистрирует все пакеты мода в канале.
     * Вызывается один раз в конструкторе {@code EchoAndCompanion}.
     */
    public static void register()
    {
        // OpenBookPacket, id 0, направление «сервер -> клиент».
        CHANNEL.messageBuilder(OpenBookPacket.class, nextPacketId++, NetworkDirection.PLAY_TO_CLIENT)
                // encoder: (пакет, буфер) -> записать поля пакета в буфер.
                .encoder(OpenBookPacket::encode)
                // decoder: буфер -> новый пакет (конструктор OpenBookPacket(FriendlyByteBuf)).
                .decoder(OpenBookPacket::new)
                // consumerMainThread: обработчик вызывается в главном потоке клиента.
                // Сигнатура Forge 1.20.1: (пакет, Supplier<NetworkEvent.Context>).
                .consumerMainThread(OpenBookPacket::handle)
                .add();
    }

    /**
     * Отправляет пакет конкретному игроку (на его клиент).
     *
     * @param packet пакет
     * @param player игрок-получатель
     */
    public static void sendToPlayer(OpenBookPacket packet, ServerPlayer player)
    {
        // PacketDistributor.PLAYER.with(() -> player) — «доставить только этому игроку».
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }
}
