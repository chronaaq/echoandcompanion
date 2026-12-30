package com.example.echoandcompanion.event;

import com.example.echoandcompanion.entity.CompanionEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.MobSpawnEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.List;

/**
 * Сюжетные «странности» мира (этап 8):
 *  1. Редкие мобы при спавне получают имя «Previous_Player» (шанс 1%).
 *  2. Раз в 5 игровых дней с шансом 20% рядом со случайным игроком
 *     в пещере (y < 30) появляется старая база: 3 блока камня, невидимая
 *     стойка с надписью «Здесь был ___» и сундук.
 *
 * Экземпляр регистрируется на шине игровых событий в EchoAndCompanion:
 *     MinecraftForge.EVENT_BUS.register(new StoryHandler());
 */
public class StoryHandler
{
    /** Шанс, что обычный моб при спавне получит имя Previous_Player (в процентах). */
    private static final int RENAME_CHANCE_PERCENT = 1;

    /** Период появления старой базы: 120000 тиков = 5 игровых дней. */
    private static final long BASE_PERIOD_TICKS = 120000L;

    /** Шанс появления старой базы в нужный день (в процентах). */
    private static final int BASE_CHANCE_PERCENT = 20;

    /** Радиус поиска пещеры вокруг игрока. */
    private static final double CAVE_RADIUS = 40.0D;

    /** Сколько раз пробуем найти подходящую пещеру. */
    private static final int CAVE_ATTEMPTS = 96;

    /** Максимальная высота пещеры (y < 30). */
    private static final int MAX_CAVE_Y = 30;

    /** Минимальная высота для поиска пещеры. */
    private static final int MIN_CAVE_Y = 5;

    /**
     * Последнее значение dayTime, для которого мы уже пытались построить базу.
     * Защищает от повторного срабатывания условия dayTime % 120000 == 0.
     */
    private long lastBaseDayTime = Long.MIN_VALUE;

    /**
     * Событие финального спавна моба (Forge 1.20.1: MobSpawnEvent.FinalizeSpawn —
     * аналог SpecialSpawn из старых версий Forge).
     * С шансом 1% обычный моб (не спутник) получает имя «§7Previous_Player».
     *
     * @param event событие спавна моба
     */
    @SubscribeEvent
    public void onSpecialSpawn(MobSpawnEvent.FinalizeSpawn event)
    {
        // Нам нужны только мобы и только серверная сторона.
        Mob mob = event.getEntity();
        if (mob == null)
        {
            return;
        }
        if (mob.level().isClientSide())
        {
            return;
        }
        // Спутника никогда не переименовываем.
        if (mob instanceof CompanionEntity)
        {
            return;
        }

        // Шанс 1%: nextInt(100) даёт 0..99; только 0 подходит.
        if (mob.getRandom().nextInt(100) < RENAME_CHANCE_PERCENT)
        {
            mob.setCustomName(Component.literal("§7Previous_Player"));
            mob.setCustomNameVisible(true);
        }
    }

    /**
     * Событие тика уровня. Раз в 5 игровых дней (dayTime % 120000 == 0)
     * с шансом 20% рядом со случайным игроком в пещере появляется старая база.
     *
     * @param event событие тика уровня
     */
    @SubscribeEvent
    public void onLevelTick(TickEvent.LevelTickEvent event)
    {
        if (event.phase != TickEvent.Phase.END)
        {
            return;
        }

        if (!(event.level instanceof ServerLevel level))
        {
            return;
        }

        long dayTime = level.getDayTime();

        // Условие выполняется ровно один тик в 5 игровых дней.
        // lastBaseDayTime защищает от повторной обработки того же дня.
        if (dayTime % BASE_PERIOD_TICKS != 0L)
        {
            return;
        }
        if (dayTime == lastBaseDayTime)
        {
            return;
        }
        lastBaseDayTime = dayTime;

        // Шанс 20%: nextInt(100) даёт 0..99; 20 и больше — базы не будет.
        if (level.random.nextInt(100) >= BASE_CHANCE_PERCENT)
        {
            return;
        }

        // Выбираем случайного игрока в этом измерении.
        List<ServerPlayer> players = level.players();
        if (players.isEmpty())
        {
            return;
        }
        ServerPlayer player = players.get(level.random.nextInt(players.size()));

        BlockPos cavePos = findCavePosition(level, player);
        if (cavePos == null)
        {
            return;
        }

        buildOldBase(level, cavePos);
    }

    /**
     * Ищет в пещере рядом с игроком место для базы:
     * y < 30, в самой точке и над ней — воздух, под ней — твёрдый блок.
     *
     * @param level  серверный мир
     * @param player игрок, вокруг которого ищем
     * @return позиция для базы или null, если пещера не найдена
     */
    private BlockPos findCavePosition(ServerLevel level, ServerPlayer player)
    {
        BlockPos base = player.blockPosition();

        for (int attempt = 0; attempt < CAVE_ATTEMPTS; attempt++)
        {
            // Случайная точка в квадрате ±40 блоков от игрока.
            int x = base.getX() + level.random.nextInt((int) (CAVE_RADIUS * 2) + 1) - (int) CAVE_RADIUS;
            int z = base.getZ() + level.random.nextInt((int) (CAVE_RADIUS * 2) + 1) - (int) CAVE_RADIUS;
            // Случайная высота от 5 до 29 (строго ниже 30).
            int y = MIN_CAVE_Y + level.random.nextInt(MAX_CAVE_Y - MIN_CAVE_Y);

            BlockPos pos = new BlockPos(x, y, z);
            BlockState at = level.getBlockState(pos);
            BlockState above = level.getBlockState(pos.above());
            BlockState below = level.getBlockState(pos.below());

            // В точке и над ней — воздух (можно поставить стойку), под ней — твёрдый блок.
            if (at.isAir() && above.isAir() && below.isSolid())
            {
                return pos;
            }
        }

        return null;
    }

    /**
     * Строит старую базу в найденной точке пещеры:
     *  - 3 блока камня;
     *  - невидимая стойка с надписью «§7Здесь был ___»;
     *  - сундук рядом.
     *
     * @param level серверный мир
     * @param pos   позиция в пещере (там воздух)
     */
    private void buildOldBase(ServerLevel level, BlockPos pos)
    {
        // Три блока камня вокруг точки (справа, сзади и по диагонали).
        BlockPos[] stonePositions = {
                pos.offset(1, 0, 0),
                pos.offset(0, 0, 1),
                pos.offset(1, 0, 1)
        };
        for (BlockPos stonePos : stonePositions)
        {
            level.setBlockAndUpdate(stonePos, Blocks.STONE.defaultBlockState());
        }

        // Стойка с надписью «Здесь был ___» — невидимая, без гравитации, неуязвимая.
        ArmorStand stand = new ArmorStand(
                level,
                pos.getX() + 0.5D,
                pos.getY(),
                pos.getZ() + 0.5D
        );
        stand.setInvisible(true);
        stand.setNoGravity(true);
        stand.setInvulnerable(true);
        stand.setCustomNameVisible(true);
        stand.setCustomName(Component.literal("§7Здесь был ___"));
        level.addFreshEntity(stand);

        // Ищем свободное место для сундука рядом (воздух в самой точке и над ней).
        BlockPos[] chestCandidates = {
                pos.offset(-1, 0, 0),
                pos.offset(0, 0, -1),
                pos.offset(-1, 0, -1),
                pos.offset(2, 0, 0),
                pos.offset(0, 0, 2)
        };
        for (BlockPos chestPos : chestCandidates)
        {
            if (level.getBlockState(chestPos).isAir() && level.getBlockState(chestPos.above()).isAir())
            {
                level.setBlockAndUpdate(chestPos, Blocks.CHEST.defaultBlockState());
                break;
            }
        }
    }
}
