package com.Fynsh.ccf;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.entity.living.LivingDropsEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Collection;

/**
 * 把玩家击杀实体时产生的掉落物也纳入掉落物功能。
 *
 * <p>原版在实体死亡流程末尾触发 {@link LivingDropsEvent}，此时战利品表掉落、
 * 自定义死亡掉落和装备掉落都已收集到事件列表中。这里把列表中的物品转交给
 * {@link CCFBlockHandler#deliver(ServerLevel, Player, ItemStack)}：能放入背包的
 * 直接入包，放不下的部分转为跟随掉落物，最后清空列表以阻止原版再次生成这些物品。</p>
 *
 * <p>只有击杀者为玩家（包括抛射物等由玩家造成的击杀）且掉落物功能开启时才接管；
 * 玩家自身的死亡掉落、创造/旁观模式击杀保持原版行为。</p>
 */
@Mod.EventBusSubscriber(modid = CCFMod.MODID, value = Dist.CLIENT)
public final class CCFEntityDropHandler {

    private CCFEntityDropHandler() {
    }

    /**
     * 以最低优先级监听，确保其他模组在同类事件中追加的掉落物也能一并处理。
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onLivingDrops(LivingDropsEvent event) {
        if (!CCFMod.followEnabled || event.isCanceled()) {
            return;
        }

        LivingEntity entity = event.getEntity();
        // 玩家自己的死亡掉落不进入掉落物功能，保持原版行为。
        if (entity instanceof Player) {
            return;
        }
        if (!(entity.level() instanceof ServerLevel level)) {
            return;
        }

        Player player = resolvePlayer(event);
        // 创造/旁观模式击杀保持原版；掉落物与玩家不在同一维度时不接管。
        if (player == null || player.isCreative() || player.isSpectator() || player.level() != level) {
            return;
        }

        Collection<ItemEntity> drops = event.getDrops();
        for (ItemEntity drop : drops) {
            ItemStack stack = drop.getItem();
            if (!stack.isEmpty()) {
                CCFBlockHandler.deliver(level, player, stack);
            }
        }
        // 物品已经入包或转为跟随掉落物，清空列表阻止原版再次把它们生成到地上。
        drops.clear();
    }

    /**
     * 找出应获得掉落物的玩家：优先取伤害来源的造成者（例如玩家本人、玩家射出的箭），
     * 若伤害来源没有造成者且该实体最近被玩家伤害过，则回退到击杀功劳归属。
     */
    private static Player resolvePlayer(LivingDropsEvent event) {
        Entity causingEntity = event.getSource().getEntity();
        if (causingEntity instanceof Player player) {
            return player;
        }
        if (event.isRecentlyHit()) {
            Entity killer = event.getEntity().getKillCredit();
            if (killer instanceof Player player) {
                return player;
            }
        }
        return null;
    }
}
