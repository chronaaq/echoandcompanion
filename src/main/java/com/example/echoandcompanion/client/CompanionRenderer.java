package com.example.echoandcompanion.client;

import com.example.echoandcompanion.entity.CompanionEntity;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.resources.ResourceLocation;

/**
 * Рендерер спутника — рисует его как обычного игрока (модель Стива).
 *
 * MobRenderer<T, M> — базовый класс для отрисовки мобов:
 *   T — тип сущности (CompanionEntity),
 *   M — модель (HumanoidModel — «человеческая» модель с головой, руками, ногами).
 *
 * Рендерер работает только на клиенте и регистрируется в ClientSetup.
 */
public class CompanionRenderer extends MobRenderer<CompanionEntity, HumanoidModel<CompanionEntity>>
{
    /**
     * Текстура модели — собственный скин спутника: чёрный силуэт с белым знаком
     * вопроса на лице (файл лежит в ресурсах мода:
     * assets/echoandcompanion/textures/entity/companion.png).
     *
     * Это стандартная развёртка скина игрока 64x64 для широкой модели (Стива).
     * Если указать несуществующий путь, спутник станет чёрно-фиолетовым
     * «отсутствующим» кубом.
     */
    private static final ResourceLocation TEXTURE =
            new ResourceLocation("echoandcompanion", "textures/entity/companion.png");

    /**
     * Конструктор рендерера. Вызывается Minecraft при регистрации рендереров.
     *
     * @param context контекст рендеринга: даёт доступ к запечённым моделям и прочему
     */
    public CompanionRenderer(EntityRendererProvider.Context context)
    {
        // super(контекст, модель, размер тени)
        // context.bakeLayer(ModelLayers.PLAYER) — берёт стандартную модель игрока (как у Стива).
        super(context, new HumanoidModel<>(context.bakeLayer(ModelLayers.PLAYER)), 0.5F);
    }

    /**
     * Какую текстуру рисовать на модели.
     *
     * @param entity сущность, которую рисуем
     * @return путь к текстуре (без префикса assets/minecraft/)
     */
    @Override
    public ResourceLocation getTextureLocation(CompanionEntity entity)
    {
        return TEXTURE;
    }
}
