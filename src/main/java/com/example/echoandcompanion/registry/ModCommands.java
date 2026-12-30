package com.example.echoandcompanion.registry;

import com.example.echoandcompanion.command.CompanionCommand;
import com.example.echoandcompanion.command.EchoCommand;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * Регистрация команд мода.
 *
 * Forge вызывает событие {@link RegisterCommandsEvent}, когда собирает
 * список команд (при запуске сервера, входе в одиночный мир, перезагрузке датапаков).
 * В этот момент нужно добавить свои команды в диспетчер.
 *
 * Экземпляр этого класса регистрируется на шине игровых событий
 * в конструкторе {@code EchoAndCompanion}:
 *
 *     MinecraftForge.EVENT_BUS.register(new ModCommands());
 */
public class ModCommands
{
    /**
     * Обработчик события регистрации команд.
     * Передаём диспетчер в каждую команду мода, чтобы они добавили себя.
     *
     * @param event событие регистрации команд
     */
    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event)
    {
        // Отладочная команда /echo (trail, inspect).
        EchoCommand.register(event.getDispatcher());

        // Отладочная команда /companion (state).
        CompanionCommand.register(event.getDispatcher());
    }
}
