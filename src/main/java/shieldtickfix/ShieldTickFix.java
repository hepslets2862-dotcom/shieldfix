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
import net.minecraft.network.chat.Component;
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
    private static final double MIN_FALL = 1.0;        // start only while falling 1+ blocks
    private static final double RADIUS = 4.5;          // enemy must be this close
    private static final int PRE_SWAP_WINDOW = 3;      // ticks a too-early mace swap is held back
    private static final int SHIELD_MIN_AGE = 3;       // hit axe only when enemy shield is raised 3+ ticks
    private static final int SHIELD_MAX_WAIT = 5;      // never wait longer than this
    private static final int COOLDOWN = 20;            // ticks of rest after a combo
    private static final int GHOST_TICKS = 10;         // 0.5 s "ghost" of a vanished enemy
    private static final boolean FOLLOWUP_HIT = false; // true = one extra mace hit in the tick after T1

    private static final Item[] AXES = {
            Items.NETHERITE_AXE, Items.DIAMOND_AXE, Items.IRON_AXE,
            Items.STONE_AXE, Items.GOLDEN_AXE, Items.WOODEN_AXE
    };

    private enum State { IDLE, SHIELD_WAIT, T1, FOLLOWUP }

    private static State state = State.IDLE;
    private static int tick = 0;
    private static int cooldownUntil = 0;
    private static int endSwap = -1;
    private static int axeSlot = -1;
    private static int preMace = -1;
    private static int preMaceTick = -1000;
    private static int waitStart = 0;
    private static int t0Tick = 0;
    private static Vec3 ghost = null;
    private static int ghostTick = -1000;
    private static Player lastEnemy = null;

    // verdict
    private static boolean evalOn = false;
    private static int evalStart = 0;
    private static double evalDy = 0;
    private static double evalFall = 0;
    private static boolean evalGround = false;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            tick++;
            LocalPlayer p = client.player;
            ClientLevel lvl = client.level;
            if (p == null || lvl == null) {
                reset();
                return;
            }

            checkEval(p);

            Player enemy = nearestEnemy(p, lvl);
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
            boolean falling = p.fallDistance >= MIN_FALL;

            if (state == State.IDLE) {
                if (tick < cooldownUntil) return;

                // hold back an early swap to a mace while a combo is possible
                if (falling && enemyNear) {
                    for (int s : pressed) {
                        if (p.getInventory().getItem(s).is(Items.MACE)) {
                            preMace = s;
                            preMaceTick = tick;
                            setCount(client.options.keyHotbarSlots[s], 0);
                        }
                    }
                }
                // no hit came: apply the held-back swap
                if (preMace >= 0 && tick - preMaceTick > PRE_SWAP_WINDOW) {
                    p.getInventory().setSelectedSlot(preMace);
                    preMace = -1;
                }

                // the user started with a hit
                if (n >= 1 && falling && enemyNear && !p.getMainHandItem().is(Items.MACE)) {
                    int ax = -1;
                    for (int s : pressed) {
                        if (p.getInventory().getItem(s).is(ItemTags.AXES)) ax = s;
                    }
                    if (ax < 0) ax = bestAxeSlot(p);
                    if (ax < 0) return; // no axe: do nothing
                    axeSlot = ax;
                    waitStart = tick;
                    state = State.SHIELD_WAIT;
                } else {
                    return;
                }
            }

            // from here the mod owns this tick's input
            for (int s : pressed) {
                if (p.getInventory().getItem(s).is(Items.MACE)) {
                    preMace = s;
                    preMaceTick = tick;
                }
            }
            setCount(atk, 0);
            for (int i = 0; i < 9; i++) setCount(client.options.keyHotbarSlots[i], 0);

            if (state == State.SHIELD_WAIT) {
                // enemy shield was raised just now: wait until it is surely active
                if (enemy != null && enemy.isUsingItem() && enemy.getUseItem().is(Items.SHIELD)
                        && enemy.getTicksUsingItem() < SHIELD_MIN_AGE
                        && tick - waitStart < SHIELD_MAX_WAIT) {
                    return;
                }
                click(client, atk, axeSlot);   // T0: hit + swap to axe
                t0Tick = tick;
                state = State.T1;
                System.out.println("[ShieldTickFix] T0 hit+axe slot=" + axeSlot + " waited=" + (tick - waitStart)
                        + " fall=" + fmt(p.fallDistance));
                return;
            }

            if (state == State.T1) {
                if (tick <= t0Tick) return;
                int m = (preMace >= 0 && p.getInventory().getItem(preMace).is(Items.MACE))
                        ? preMace : bestMaceSlot(p, lastEnemy);
                preMace = -1;
                if (m >= 0) {
                    click(client, atk, m);     // T1: hit + swap to mace
                    evalOn = true;
                    evalStart = tick;
                    evalDy = p.getDeltaMovement().y;
                    evalFall = p.fallDistance;
                    evalGround = p.onGround();
                    System.out.println("[ShieldTickFix] T1 hit+mace slot=" + m + " fall=" + fmt(p.fallDistance)
                            + " ground=" + p.onGround());
                } else {
                    say("[ШЕЛ] булавы в хотбаре нет");
                }
                if (m >= 0 && FOLLOWUP_HIT) {
                    state = State.FOLLOWUP;
                } else {
                    finish();
                }
                return;
            }

            if (state == State.FOLLOWUP) {
                click(client, atk, -1);
                finish();
            }
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (endSwap >= 0 && client.player != null) {
                client.player.getInventory().setSelectedSlot(endSwap);
            }
            endSwap = -1;
        });
    }

    // ---------------- helpers ----------------

    private static void click(Minecraft client, KeyMapping atk, int swapAfter) {
        setCount(atk, 1);
        // vanilla ignores clicks for 10 ticks after a miss
        ((ShieldTickFixMinecraftAccessor) (Object) client).shieldtickfix$setMissTime(0);
        endSwap = swapAfter;
    }

    private static void finish() {
        state = State.IDLE;
        cooldownUntil = tick + COOLDOWN;
    }

    private static void reset() {
        state = State.IDLE;
        endSwap = -1;
        preMace = -1;
        ghost = null;
        evalOn = false;
    }

    private static void checkEval(LocalPlayer p) {
        if (!evalOn) return;
        double dy = p.getDeltaMovement().y;
        if (tick > evalStart && evalDy < -0.4 && dy > -0.15) {
            say("[OK] слем прошёл");
            evalOn = false;
        } else if (tick - evalStart >= 4) {
            say("[НЕЯСНО] слем не подтвердился (fall=" + fmt(evalFall) + ", земля=" + evalGround + ")");
            evalOn = false;
        }
    }

    private static Player nearestEnemy(LocalPlayer p, ClientLevel lvl) {
        Player best = null;
        double bd = RADIUS;
        for (Player o : lvl.players()) {
            if (o == p || !o.isAlive() || o.isSpectator()) continue;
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

    private static void say(String msg) {
        Minecraft.getInstance().gui.hud.setOverlayMessage(Component.literal(msg), false);
        System.out.println("[ShieldTickFix] " + msg);
    }

    private static String fmt(double d) {
        return String.format("%.2f", d);
    }

    private static int getCount(KeyMapping k) {
        return ((ShieldTickFixAccessor) (Object) k).shieldtickfix$getClickCount();
    }

    private static void setCount(KeyMapping k, int v) {
        ((ShieldTickFixAccessor) (Object) k).shieldtickfix$setClickCount(v);
    }
}
