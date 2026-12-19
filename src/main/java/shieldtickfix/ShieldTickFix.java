package shieldtickfix;

import java.util.ArrayList;
import java.util.List;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.phys.Vec3;
import shieldtickfix.mixin.ShieldTickFixAccessor;
import shieldtickfix.mixin.ShieldTickFixMinecraftAccessor;

public class ShieldTickFix implements ClientModInitializer {

    // ---------------- settings ----------------
    private static final double MIN_FALL = 1.0;          // work only while falling 1+ blocks
    private static final int LANDING_GRACE = 10;         // ticks after landing the combo still works
    private static final double RADIUS = 4.5;            // enemy must be this close
    private static final int PRE_SWAP_WINDOW = 3;        // ticks an early mace press is held back
    private static final int SHIELD_ACTIVE_AGE = 5;      // raised shield counts from this tick of use
    private static final int SHIELD_MAX_WAIT = 7;        // never hold your first click longer than this
    private static final int SECOND_CLICK_WINDOW = 5;    // ticks to give the 2nd click after the axe hit
    private static final int COOLDOWN = 12;              // rest after a finished stun slam
    private static final int GHOST_TICKS = 10;           // 0.5 s "ghost" of a vanished enemy
    private static final double MACE_REACH = 3.0;    // mace reach
    private static final int MACE_WAIT_TICKS = 5;    // max wait until the enemy is within mace reach

    private static final Item[] AXES = {
            Items.NETHERITE_AXE, Items.DIAMOND_AXE, Items.IRON_AXE,
            Items.STONE_AXE, Items.GOLDEN_AXE, Items.WOODEN_AXE
    };

    private enum State { IDLE, SHIELD_WAIT, WAIT2 }

    private static State state = State.IDLE;
    private static int tick = 0;
    private static int cooldownUntil = 0;
    private static int axeSlot = -1;
    private static int preMace = -1;
    private static int preMaceTick = -1000;
    private static int waitStart = 0;
    private static int t0Tick = 0;
    private static int deadline = 0;
    private static int pendingClicks = 0;
    private static int lastFallTick = -1000;
    private static int pendingSwap = -1;   // slot to select right before the hit
    private static Vec3 ghost = null;
    private static int ghostTick = -1000;
    private static Player lastEnemy = null;
    private static int t1Wait = -1;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            tick++;
            LocalPlayer p = client.player;
            ClientLevel lvl = client.level;
            if (p == null || lvl == null || client.gameMode == null) {
                reset();
                return;
            }

            // a swap that was not used by a hit in the previous tick: apply it now
            if (pendingSwap >= 0) {
                p.getInventory().setSelectedSlot(pendingSwap);
                pendingSwap = -1;
            }

            // nearest enemy player that holds a shield (no shield = the mod does nothing)
            Player enemy = nearestShieldEnemy(p, lvl);
            if (enemy != null) {
                ghost = enemy.position();
                ghostTick = tick;
                lastEnemy = enemy;
            }
            boolean enemyNear = enemy != null
                    || (ghost != null && tick - ghostTick <= GHOST_TICKS
                        && ghost.distanceTo(p.position()) <= RADIUS);

            KeyMapping atk = client.options.keyAttack;
            int n = getCount(atk);
            List<Integer> pressed = pressedSlots(client);
            if (p.fallDistance >= MIN_FALL) lastFallTick = tick;
            boolean falling = tick - lastFallTick <= LANDING_GRACE;

            // 2nd click did not come in time: reset, next click is a fresh "hit + axe"
            if (state == State.WAIT2 && tick > deadline && pendingClicks == 0) {
                cancel(p);
            }

            if (state == State.IDLE) {
                if (tick < cooldownUntil) return;

                // hold back an early press of a mace while a combo is possible
                if (falling && enemyNear) {
                    for (int s : pressed) {
                        if (p.getInventory().getItem(s).is(Items.MACE)) {
                            preMace = s;
                            preMaceTick = tick;
                            setCount(client.options.keyHotbarSlots[s], 0);
                        }
                    }
                }
                // no combo started: apply the held-back swap
                if (preMace >= 0 && tick - preMaceTick > PRE_SWAP_WINDOW) {
                    p.getInventory().setSelectedSlot(preMace);
                    preMace = -1;
                }

                // click 1: start of the combo
                if (!(n >= 1 && falling && enemyNear) || p.getMainHandItem().is(Items.MACE)) return;

                int ax = -1;
                for (int s : pressed) {
                    if (p.getInventory().getItem(s).is(ItemTags.AXES)) ax = s;
                }
                if (ax < 0) ax = bestAxeSlot(p);
                if (ax < 0) return; // no axe: do nothing

                axeSlot = ax;
                waitStart = tick;
                pendingClicks = n - 1;     // extra clicks in the same tick = the 2nd click
                state = State.SHIELD_WAIT;
                setCount(atk, 0);
                for (int i = 0; i < 9; i++) setCount(client.options.keyHotbarSlots[i], 0);
            } else {
                // combo already running
                pendingClicks += n;
                setCount(atk, 0);
                for (int s : pressed) {
                    if (p.getInventory().getItem(s).is(Items.MACE)) {
                        preMace = s;
                        preMaceTick = tick;
                        setCount(client.options.keyHotbarSlots[s], 0);
                    }
                }
            }

            if (state == State.SHIELD_WAIT) {
                // the shield was raised just now: it is not active for the first ticks, hold the click
                boolean young = enemy != null && enemy.isUsingItem() && enemy.getUseItem().is(Items.SHIELD)
                        && enemy.getTicksUsingItem() < SHIELD_ACTIVE_AGE;
                if (young && tick - waitStart < SHIELD_MAX_WAIT) return;

                click(client, p, atk, axeSlot);     // T0: your click, axe in hand
                t0Tick = tick;
                deadline = tick + SECOND_CLICK_WINDOW;
                state = State.WAIT2;
                return;
            }

            // T1: second click (too fast ones were held until now) -> your click with the mace
            if (state == State.WAIT2 && tick > t0Tick && pendingClicks > 0) {
                if (t1Wait < 0) t1Wait = tick;
                // mace reach is shorter than the axe/spear reach: wait until the enemy is within reach
                if (!p.onGround() && tick - t1Wait < MACE_WAIT_TICKS && outOfMaceReach(p, lastEnemy)) return;

                int m = (preMace >= 0 && p.getInventory().getItem(preMace).is(Items.MACE))
                        ? preMace : bestMaceSlot(p, lastEnemy);
                click(client, p, atk, m);           // m < 0 = no mace: plain click, no swap
                preMace = -1;
                pendingClicks = 0;
                t1Wait = -1;
                state = State.IDLE;
                cooldownUntil = tick + COOLDOWN;
            }
        });
    }

    /** Called by the mixin at the very start of the game's own attack click. */
    public static void beforeAttack() {
        if (pendingSwap < 0) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.getInventory().setSelectedSlot(pendingSwap);
        }
        pendingSwap = -1;
    }

    // ---------------- helpers ----------------

    /** Simulates your own LMB click. The swap is applied right before the game handles it. */
    private static void click(Minecraft client, LocalPlayer p, KeyMapping atk, int slot) {
        // a charging spear (RMB held) makes the game ignore LMB: release it first
        if (p.isUsingItem()) {
            client.gameMode.releaseUsingItem(p);
        }
        // vanilla ignores clicks for 10 ticks after a miss
        ((ShieldTickFixMinecraftAccessor) (Object) client).shieldtickfix$setMissTime(0);
        pendingSwap = slot;
        setCount(atk, 1);
    }

    private static boolean outOfMaceReach(LocalPlayer p, Player e) {
        if (e == null || !e.isAlive()) return false;
        return e.getBoundingBox().distanceToSqr(p.getEyePosition()) > MACE_REACH * MACE_REACH;
    }

    private static void cancel(LocalPlayer p) {
        state = State.IDLE;
        pendingClicks = 0;
        t1Wait = -1;
        if (preMace >= 0 && p.getInventory().getItem(preMace).is(Items.MACE)) {
            p.getInventory().setSelectedSlot(preMace);
        }
        preMace = -1;
    }

    private static void reset() {
        state = State.IDLE;
        preMace = -1;
        pendingClicks = 0;
        pendingSwap = -1;
        t1Wait = -1;
        ghost = null;
    }

    private static boolean hasShield(Player o) {
        return o.getMainHandItem().is(Items.SHIELD) || o.getOffhandItem().is(Items.SHIELD);
    }

    private static Player nearestShieldEnemy(LocalPlayer p, ClientLevel lvl) {
        Player best = null;
        double bd = RADIUS;
        for (Player o : lvl.players()) {
            if (o == p || !o.isAlive() || o.isSpectator() || !hasShield(o)) continue;
            double d = o.distanceTo(p);
            if (d <= bd) {
                bd = d;
                best = o;
            }
        }
        return best;
    }

    private static List<Integer> pressedSlots(Minecraft client) {
        List<Integer> list = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            if (getCount(client.options.keyHotbarSlots[i]) > 0) list.add(i);
        }
        return list;
    }

    private static int bestAxeSlot(LocalPlayer p) {
        for (Item it : AXES) {
            for (int i = 0; i < 9; i++) {
                if (p.getInventory().getItem(i).is(it)) return i;
            }
        }
        for (int i = 0; i < 9; i++) {
            if (p.getInventory().getItem(i).is(ItemTags.AXES)) return i;
        }
        return -1;
    }

    private static int bestMaceSlot(LocalPlayer p, LivingEntity target) {
        double fall = p.fallDistance;
        double armor = target != null ? target.getArmorValue() : 20.0;
        double toughness = target != null ? target.getAttributeValue(Attributes.ARMOR_TOUGHNESS) : 8.0;

        var enchants = p.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        var density = enchants.getOrThrow(Enchantments.DENSITY);
        var breach = enchants.getOrThrow(Enchantments.BREACH);

        int bestSlot = -1;
        double bestDmg = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack s = p.getInventory().getItem(i);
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

    private static int getCount(KeyMapping k) {
        return ((ShieldTickFixAccessor) (Object) k).shieldtickfix$getClickCount();
    }

    private static void setCount(KeyMapping k, int v) {
        ((ShieldTickFixAccessor) (Object) k).shieldtickfix$setClickCount(v);
    }
}
