package shieldtickfix;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import shieldtickfix.mixin.ShieldTickFixAccessor;
import shieldtickfix.mixin.ShieldTickFixMinecraftAccessor;

public class ShieldTickFix implements ClientModInitializer {

    private static final double MIN_FALL = 1.0;
    private static final double SLAM_FALL = 1.6;  // the server needs > 1.5
    private static final int EXTRA_WAIT = 1;      // ticks between the swap and the auto mace hit
    private static final int MAX_HOLD = 3;
    private static final int MAX_CLICKS = 6;

    private record Step(boolean click, int swapAfter, boolean auto) {}

    private static class Eval {
        int startTick;
        double dyBefore;
        String held;
        boolean heldMace;
        String hit;
        boolean shieldUp;
        double fall;
        boolean ground;
        int gap;
        boolean auto;
    }

    private static final ArrayDeque<Step> queue = new ArrayDeque<>();
    private static int endSwap = -1;
    private static int autoWait = 0;
    private static int autoHold = 0;

    private static int tickNo = 0;
    private static int lastAxeTick = -1000;
    private static Eval eval = null;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            tickNo++;
            LocalPlayer p = client.player;
            if (p == null) {
                queue.clear();
                endSwap = -1;
                eval = null;
                return;
            }

            // did the last mace hit turn into a slam? (a slam bounces the player up)
            if (eval != null) {
                double dy = p.getDeltaMovement().y;
                if (eval.dyBefore < -0.4 && dy > -0.15) {
                    report(p, true, eval);
                    eval = null;
                } else if (tickNo - eval.startTick >= 4) {
                    report(p, false, eval);
                    eval = null;
                }
            }

            KeyMapping atk = client.options.keyAttack;
            int n = Math.min(getCount(atk), MAX_CLICKS);
            List<Integer> slots = new ArrayList<>();
            for (int i = 0; i < 9; i++) {
                if (getCount(client.options.keyHotbarSlots[i]) > 0) slots.add(i);
            }

            boolean fresh = n >= 1 && p.fallDistance >= MIN_FALL && (n >= 2 || !slots.isEmpty());
            if (!fresh && queue.isEmpty()) return;

            if (fresh) {
                queue.removeIf(Step::auto);
                slots.sort(Comparator.comparingInt(s -> rank(p.getInventory().getItem(s))));
                for (int i = 0; i < n; i++) {
                    queue.add(new Step(true, i < slots.size() ? slots.get(i) : -1, false));
                }
                for (int i = n; i < slots.size(); i++) {
                    queue.add(new Step(false, slots.get(i), false));
                }
                setCount(atk, 0);
                for (int i = 0; i < 9; i++) setCount(client.options.keyHotbarSlots[i], 0);
            }

            Step head = queue.peek();
            if (head != null && head.auto()) {
                if (autoWait > 0) { autoWait--; return; }
                if (p.onGround()) {
                    queue.poll();
                    say(p, "[ВИНА ТВОЯ] автоудар пропущен: ты уже приземлился (бей топором раньше)");
                    return;
                }
                if (p.fallDistance < SLAM_FALL && autoHold++ < MAX_HOLD) return;
            }

            Step s = queue.poll();
            if (s == null) return;

            boolean doClick = s.click() && !(s.auto() && p.fallDistance < MIN_FALL);
            if (s.auto() && !doClick) {
                say(p, "[ВИНА ТВОЯ] автоудар пропущен: падение слишком маленькое (" + fmt(p.fallDistance) + ")");
            }

            // look at what the click will hit
            HitResult hr = client.hitResult;
            String hitType = hr == null ? "MISS" : hr.getType().name();
            boolean shieldUp = hr instanceof EntityHitResult ehr
                    && ehr.getEntity() instanceof LivingEntity le && le.isBlocking();
            ItemStack heldStack = p.getMainHandItem();

            if (doClick) {
                setCount(atk, 1);
                ((ShieldTickFixMinecraftAccessor) (Object) client).shieldtickfix$setMissTime(0);

                if (heldStack.is(ItemTags.AXES)) {
                    lastAxeTick = tickNo;
                    System.out.println("[ShieldTickFix] ТОПОР hit=" + hitType + " shieldUp=" + shieldUp
                            + " fall=" + fmt(p.fallDistance));
                }
                if (s.auto() || heldStack.is(Items.MACE)) {
                    Eval e = new Eval();
                    e.startTick = tickNo;
                    e.dyBefore = p.getDeltaMovement().y;
                    e.held = heldStack.getItem().toString();
                    e.heldMace = heldStack.is(Items.MACE);
                    e.hit = hitType;
                    e.shieldUp = shieldUp;
                    e.fall = p.fallDistance;
                    e.ground = p.onGround();
                    e.gap = tickNo - lastAxeTick;
                    e.auto = s.auto();
                    if (!e.heldMace) {
                        report(p, false, e);   // no point waiting
                        eval = null;
                    } else {
                        eval = e;
                    }
                }
            }
            endSwap = s.swapAfter();

            if (doClick && !s.auto() && s.swapAfter() >= 0 && queue.isEmpty()
                    && heldStack.is(ItemTags.AXES)
                    && p.getInventory().getItem(s.swapAfter()).is(Items.MACE)) {
                queue.add(new Step(true, -1, true));
                autoWait = EXTRA_WAIT;
                autoHold = 0;
            }
            System.out.println("[ShieldTickFix] step click=" + doClick + " swapAfter=" + s.swapAfter()
                    + " auto=" + s.auto() + " left=" + queue.size() + " held=" + heldStack.getItem()
                    + " fall=" + fmt(p.fallDistance) + " ground=" + p.onGround()
                    + " hit=" + hitType + " charge=" + fmt(p.getAttackStrengthScale(0.5F)));
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (endSwap >= 0 && client.player != null) {
                client.player.getInventory().setSelectedSlot(endSwap);
            }
            endSwap = -1;
        });
    }

    private static void report(LocalPlayer p, boolean ok, Eval e) {
        String v;
        if (ok) {
            v = "[OK] слем прошёл (топор -> булава: " + e.gap + " тик.)";
        } else if (!e.heldMace) {
            v = "[ВИНА МОДА] в руке был " + e.held + ", а не булава: свап не успел";
        } else if (e.ground || e.fall < 1.5) {
            v = "[ВИНА ТВОЯ] мало падения или уже на земле (fall=" + fmt(e.fall) + ")";
        } else if (!e.hit.equals("ENTITY")) {
            v = "[ВИНА ТВОЯ] прицел был не на враге (" + e.hit + ")";
        } else if (e.shieldUp) {
            v = "[ВИНА ТВОЯ/ТОПОРА] щит врага ещё был поднят: топор его не пробил";
        } else {
            v = "[НЕЯСНО] всё было ок, слем не подтвердился. Тиков после топора: " + e.gap
                    + (e.gap <= 1 ? " -> попробуй EXTRA_WAIT +1" : " -> возможно пинг или кулдаун");
        }
        say(p, v);
        System.out.println("[ShieldTickFix] ИТОГ " + v + " | held=" + e.held + " hit=" + e.hit
                + " fall=" + fmt(e.fall) + " ground=" + e.ground + " shieldUp=" + e.shieldUp
                + " gap=" + e.gap + " auto=" + e.auto);
    }

    private static void say(LocalPlayer p, String msg) {
        Minecraft.getInstance().gui.hud.setOverlayMessage(Component.literal(msg), false);
        System.out.println("[ShieldTickFix] " + msg);
    }

    private static String fmt(double d) {
        return String.format("%.2f", d);
    }

    private static int rank(ItemStack s) {
        if (s.is(Items.MACE)) return 2;
        if (s.is(ItemTags.AXES)) return 1;
        return 0;
    }

    private static int getCount(KeyMapping k) {
        return ((ShieldTickFixAccessor) (Object) k).shieldtickfix$getClickCount();
    }

    private static void setCount(KeyMapping k, int v) {
        ((ShieldTickFixAccessor) (Object) k).shieldtickfix$setClickCount(v);
    }
}
