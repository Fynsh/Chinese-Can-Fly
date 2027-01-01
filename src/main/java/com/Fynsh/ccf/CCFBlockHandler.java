package com.Fynsh.ccf;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * 把玩家挖掘方块时产生的掉落物直接送入背包；背包已满时转为“跟随掉落物”。
 *
 * <p>实现上不取消 {@link BlockEvent.BreakEvent}，而是让原版完整执行破坏流程，
 * 因此工具耐久消耗、方块经验、统计/进度、{@code Block#playerDestroy}、容器内容物
 * 等行为都与原版一致。随后在 {@link EntityJoinLevelEvent} 中拦截本次破坏在方块位置
 * 附近生成的 {@link ItemEntity}，把物品转运进背包并取消该实体加入世界。</p>
 *
 * <p>入包与跟随掉落物的转运逻辑同时被 {@link CCFEntityDropHandler} 复用于实体掉落物。</p>
 */
@EventBusSubscriber(modid = CCFMod.MODID, value = Dist.CLIENT)
public final class CCFBlockHandler {

    /** 判定“这是该方块产出的掉落物”的水平/竖直半径（方块）。 */
    private static final double CAPTURE_RADIUS = 1.5D;

    /** 最近发生的破坏记录，同一服务端 tick 内有效，用于匹配随后生成的掉落物。 */
    private static final List<DropCapture> CAPTURES = new ArrayList<>();

    /** 生成跟随掉落物时置位，避免其加入世界时再次被本处理器拦截。 */
    private static boolean spawningFollowItem;

    private CCFBlockHandler() {
    }

    /**
     * 一次玩家破坏方块时产生的掉落物生成上下文。
     *
     * @param level  发生破坏的维度
     * @param pos    被破坏方块的位置
     * @param player 破坏方块的玩家
     */
    private record DropCapture(ServerLevel level, BlockPos pos, Player player) {
    }

    @SubscribeEvent
    public static void onBlockBreak(BlockEvent.BreakEvent event) {
        if (!CCFMod.followEnabled || event.isCanceled()) {
            return;
        }
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }

        Player player = event.getPlayer();
        // 创造/旁观模式不接管掉落物，保持原版行为。
        if (player.isCreative() || player.isSpectator()) {
            return;
        }

        CAPTURES.add(new DropCapture(level, event.getPos().immutable(), player));
    }

    /**
     * 掉落物都在本次服务端 tick 内同步生成，tick 结束时清空记录即可，
     * 无需额外的定时清理逻辑。
     */
    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        CAPTURES.clear();
    }

    @SubscribeEvent
    public static void onEntityJoin(EntityJoinLevelEvent event) {
        if (!CCFMod.followEnabled || spawningFollowItem || event.isCanceled() || event.loadedFromDisk()) {
            return;
        }
        if (event.getLevel().isClientSide()) {
            return;
        }
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        if (!(event.getEntity() instanceof ItemEntity item) || item.getItem().isEmpty()) {
            return;
        }
        // 跟随掉落物本身不参与捕获，避免递归。
        if (isFollowingItem(item)) {
            return;
        }

        Player player = findBreakingPlayer(level, item);
        if (player == null) {
            return;
        }

        event.setCanceled(true);
        deliver(level, player, item.getItem());
    }

    private static boolean isFollowingItem(ItemEntity item) {
        return item.hasData(CCFAttachments.FOLLOW_DATA)
                && item.getExistingData(CCFAttachments.FOLLOW_DATA)
                        .map(data -> data.getBoolean(CCFFollowHandler.TAG_FOLLOWING))
                        .orElse(false);
    }

    /**
     * 查找本次掉落物对应的破坏者。只匹配同一维度、且在
     * {@link #CAPTURE_RADIUS} 范围内的破坏记录。
     */
    private static Player findBreakingPlayer(ServerLevel level, ItemEntity item) {
        for (DropCapture capture : CAPTURES) {
            if (capture.level() != level) {
                continue;
            }
            BlockPos pos = capture.pos();
            double dx = pos.getX() + 0.5D - item.getX();
            double dy = pos.getY() + 0.5D - item.getY();
            double dz = pos.getZ() + 0.5D - item.getZ();
            if (dx * dx + dy * dy + dz * dz <= CAPTURE_RADIUS * CAPTURE_RADIUS) {
                return capture.player();
            }
        }
        return null;
    }

    /**
     * 把掉落物放入背包；放不下的部分转为跟随掉落物。
     *
     * <p>{@link net.minecraft.world.entity.player.Inventory#add(ItemStack)} 会直接修改传入的
     * {@link ItemStack}：已放入背包的数量会从栈中扣除，剩余数量继续留在栈中（返回值只表示
     * 是否放入了至少一部分，不能用来判断是否已全部放入）。因此调用后检查栈是否为空，
     * 非空部分转为跟随掉落物即可。</p>
     */
    static void deliver(ServerLevel level, Player player, ItemStack stack) {
        player.getInventory().add(stack);
        if (!stack.isEmpty()) {
            spawnFollowItem(level, player, stack);
        }
    }

    private static void spawnFollowItem(ServerLevel level, Player player, ItemStack stack) {
        ItemEntity item = new ItemEntity(
                level,
                player.getX(),
                player.getY() + CCFFollowHandler.TARGET_Y_OFFSET,
                player.getZ(),
                stack
        );
        item.setNoGravity(true);
        item.setPickUpDelay(0);

        CompoundTag data = new CompoundTag();
        data.putBoolean(CCFFollowHandler.TAG_FOLLOWING, true);
        data.putInt(CCFFollowHandler.TAG_FOLLOW_TICKS, CCFConfig.getFollowingTime());
        item.setData(CCFAttachments.FOLLOW_DATA, data);

        spawningFollowItem = true;
        try {
            level.addFreshEntity(item);
        } finally {
            spawningFollowItem = false;
        }
    }
}
