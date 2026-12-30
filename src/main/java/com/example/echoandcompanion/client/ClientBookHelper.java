package com.example.echoandcompanion.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.BookViewScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;

import java.util.List;

/**
 * Клиентский помощник для открытия книги.
 *
 * ВАЖНО: этот класс использует клиентские классы Minecraft (Minecraft.getInstance(),
 * BookViewScreen) и существует только на клиенте. На выделенном сервере его
 * вызывать нельзя — поэтому вызов спрятан за DistExecutor.unsafeRunWhenOn(Dist.CLIENT, ...)
 * в OpenBookPacket.handle.
 */
public final class ClientBookHelper
{
    /**
     * Утилитарный класс: только статические методы.
     */
    private ClientBookHelper()
    {
    }

    /**
     * Открывает стандартный экран книги Minecraft (BookViewScreen)
     * со страницами, пришедшими с сервера.
     *
     * BookViewScreen умеет сам рисовать страницу, переносить текст и
     * листать страницы стрелками/кнопками. Ему нужен только «источник страниц» —
     * анонимная реализация интерфейса BookAccess:
     *   getPageCount()  — сколько всего страниц;
     *   getPageRaw(i)   — текст страницы с номером i (с нуля).
     *
     * @param pages список страниц (каждая строка списка — текст одной страницы)
     */
    public static void openBook(List<String> pages)
    {
        Minecraft.getInstance().setScreen(new BookViewScreen(new BookViewScreen.BookAccess()
        {
            /**
             * @return количество страниц книги
             */
            @Override
            public int getPageCount()
            {
                return pages.size();
            }

            /**
             * @param index номер страницы (0 — первая)
             * @return текст страницы как компонент (обычный текст без цветов)
             */
            @Override
            public FormattedText getPageRaw(int index)
            {
                return Component.literal(pages.get(index));
            }
        }));
    }
}
