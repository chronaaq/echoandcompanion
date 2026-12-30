package com.example.echoandcompanion.network;

import com.example.echoandcompanion.client.ClientBookHelper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Пакет «сервер -> клиент»: открыть игроку интерфейс книги с указанными страницами.
 *
 * Сервер собирает текст Книги Слухов и упаковывает его в страницы, затем шлёт
 * этот пакет. Клиент получает список строк-страниц и открывает BookViewScreen
 * (стандартный экран книги Minecraft) — с листанием стрелками.
 *
 * Формат в байтах:
 *   int  размер списка страниц
 *   для каждой страницы: строка (writeUtf/readUtf, максимум 32767 символов)
 */
public class OpenBookPacket
{
    /** Страницы книги: каждая строка списка — текст одной страницы. */
    public final List<String> pages;

    /**
     * @param pages готовые страницы книги
     */
    public OpenBookPacket(List<String> pages)
    {
        this.pages = pages;
    }

    /**
     * Конструктор для чтения из сети (его вызывает decoder в ModNetwork).
     *
     * @param buf входящий буфер
     */
    public OpenBookPacket(FriendlyByteBuf buf)
    {
        int size = buf.readInt();
        List<String> list = new ArrayList<>(Math.max(0, size));
        for (int i = 0; i < size; i++)
        {
            list.add(buf.readUtf(32767));
        }
        this.pages = list;
    }

    /**
     * Записывает пакет в буфер (encoder).
     *
     * @param buf исходящий буфер
     */
    public void encode(FriendlyByteBuf buf)
    {
        buf.writeInt(pages.size());
        for (String page : pages)
        {
            buf.writeUtf(page, 32767);
        }
    }

    /**
     * Обработчик пакета (consumerMainThread).
     *
     * В Forge 1.20.1 обработчик получает не сам контекст, а Supplier<NetworkEvent.Context>:
     * контекст создаётся только для сетевого потока, а нам нужен главный поток клиента,
     * поэтому берём ctx.get() и кладём работу в очередь через ctx.enqueueWork(...).
     *
     * @param packet      полученный пакет
     * @param ctxSupplier поставщик контекста события сети
     */
    public static void handle(OpenBookPacket packet, Supplier<NetworkEvent.Context> ctxSupplier)
    {
        NetworkEvent.Context ctx = ctxSupplier.get();

        // enqueueWork выполняет код в главном потоке (клиента для PLAY_TO_CLIENT).
        // DistExecutor.unsafeRunWhenOn гарантирует, что ClientBookHelper (клиентский класс)
        // не будет загружен на выделенном сервере, где нет Minecraft.getInstance().
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(
                Dist.CLIENT,
                () -> () -> ClientBookHelper.openBook(packet.pages)));

        // Помечаем пакет обработанным, чтобы Forge не ругался на «необработанный пакет».
        ctx.setPacketHandled(true);
    }
}
