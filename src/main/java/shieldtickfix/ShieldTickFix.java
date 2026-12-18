package shieldtickfix;

import java.util.List;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

public class ShieldTickFix implements ClientModInitializer {

    private static final double MIN_FALL = 1.0;
    private static final double REACH = 4.5;

    private static boolean prevDown = false;
    private static boolean clickThisTick = false;
    private static boolean axeBefore = false;
    private static boolean armed = false;
    private static boolean clickedWithAxe = false;
    private static LivingEntity lastTarget = null;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            if (client.player == null) {
                prevDown = false;
                armed = false;
                clickThisTick = false;
                return;
            }

            // 1) act on a click made in the previous tick
            if (armed) {
                armed = false;
                handle(client);
            }

            // 2) detect a new attack click this tick
            boolean down = client.options.keyAttack.isDown();
            if (down && !prevDown) {
                clickThisTick = true;
                axeBefore = client.player.getMainHandItem().is(ItemTags.AXES);
                lastTarget = null;
                HitResult hr = client.hitResult;
                if (hr instanceof EntityHitResult ehr && ehr.getEntity() instanceof LivingEntity le) {
                    lastTarget = le;
                }
            }
            prevDown = down;
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (!clickThisTick) return;
            clickThisTick = false;
            if (client.player == null) return;
            boolean axeAfter = client.player.getMainHandItem().is(ItemTags.AXES);
            clickedWithAxe = axeBefore || axeAfter;
            armed = true;
        });
    }

    private static void handle(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (player == null || mc.gameMode == null || mc.level == null) return;
        if (!clickedWithAxe) return;

        double fall = player.fallDistance;
        if (fall < MIN_FALL) return;

        Entity target = resolveTarget(mc, player);
        int slot = bestMaceSlot(player, fall, target instanceof LivingEntity le ? le : null);
        if (slot < 0) return;

        if (player.getInventory().getSelectedSlot() != slot) {
            player.getInventory().setSelectedSlot(slot);
        }
        if (target != null) {
            mc.gameMode.attack(player, target);
        }
        player.swing(InteractionHand.MAIN_HAND);
    }

    private static Entity resolveTarget(Minecraft mc, LocalPlayer player) {
        HitResult hr = mc.hitResult;
        if (hr instanceof EntityHitResult ehr && ehr.getEntity() instanceof LivingEntity le
                && le != player && le.isAlive()) {
            return le;
        }
        if (lastTarget != null && lastTarget.isAlive() && lastTarget.distanceTo(player) <= REACH) {
            return lastTarget;
        }
        List<LivingEntity> list = player.level().getEntitiesOfClass(
                LivingEntity.class,
                player.getBoundingBox().inflate(REACH),
                e -> e != player && e.isAlive() && !e.isSpectator());
        LivingEntity best = null;
        double bestDist = Double.MAX_VALUE;
        for (LivingEntity e : list) {
            double d = e.distanceTo(player);
            if (d < bestDist && d <= REACH) {
                bestDist = d;
                best = e;
            }
        }
        return best;
    }

    private static int bestMaceSlot(LocalPlayer player, double fall, LivingEntity target) {
        double armor = target != null ? target.getArmorValue() : 20.0;
        double toughness = target != null ? target.getAttributeValue(Attributes.ARMOR_TOUGHNESS) : 8.0;

        var enchants = player.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        var density = enchants.getOrThrow(Enchantments.DENSITY);
        var breach = enchants.getOrThrow(Enchantments.BREACH);

        int bestSlot = -1;
        double bestDmg = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack s = player.getInventory().getItem(i);
            if (!s.is(Items.MACE)) continue;
            int dLvl = EnchantmentHelper.getItemEnchantmentLevel(density, s);
            int bLvl = EnchantmentHelper.getItemEnchantmentLevel(breach, s);
            double dmg = estimate(fall, dLvl, bLvl, armor, toughness);
            if (dmg > bestDmg) {
                bestDmg = dmg;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    private static double estimate(double fall, int density, int breach, double armor, double toughness) {
        double bonus;
        if (fall <= 3.0) bonus = 4.0 * fall;
        else if (fall <= 8.0) bonus = 12.0 + 2.0 * (fall - 3.0);
        else bonus = 22.0 + (fall - 8.0);
        double dmg = 6.0 + bonus + 0.5 * density * fall;

        double effArmor = armor * Math.max(0.0, 1.0 - 0.15 * breach);
        double x = Math.min(20.0, Math.max(effArmor / 5.0, effArmor - dmg / (2.0 + toughness / 4.0)));
        return dmg * (1.0 - x / 25.0);
    }
}
