package shieldtickfix;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import shieldtickfix.mixin.ShieldTickFixAccessor;

public class ShieldTickFix implements ClientModInitializer {

    private static final double MIN_FALL = 1.0;
    private static final int MAX_CLICKS = 6;

    // auto = click added by the mod to complete a slam
    private record Step(boolean click, int swapAfter, boolean auto) {}

    private static final ArrayDeque<Step> queue = new ArrayDeque<>();
    private static int endSwap = -1;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            LocalPlayer p = client.player;
            if (p == null) {
                queue.clear();
                endSwap = -1;
                return;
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
                System.out.println("[ShieldTickFix] input clicks=" + n + " slots=" + slots
                        + " fall=" + p.fallDistance);
                // the user clicked himself: drop the mod's own pending click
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

            Step s = queue.poll();
            if (s != null) {
                // an auto click is skipped if the player already landed
                boolean doClick = s.click() && !(s.auto() && p.fallDistance < MIN_FALL);
                if (doClick) {
                    setCount(atk, 1);
                    // vanilla ignores clicks for 10 ticks after a miss
                    ((shieldtickfix.mixin.ShieldTickFixMinecraftAccessor) (Object) client)
                            .shieldtickfix$setMissTime(0);
                }
                endSwap = s.swapAfter();

                // forgiveness: axe hit + swap to mace and no mace click queued -> slam for the user
                if (doClick && !s.auto() && s.swapAfter() >= 0 && queue.isEmpty()
                        && p.getMainHandItem().is(ItemTags.AXES)
                        && p.getInventory().getItem(s.swapAfter()).is(Items.MACE)) {
                    queue.add(new Step(true, -1, true));
                }
                System.out.println("[ShieldTickFix] step click=" + doClick + " swapAfter=" + s.swapAfter()
                        + " auto=" + s.auto() + " left=" + queue.size());
            }
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (endSwap >= 0 && client.player != null) {
                client.player.getInventory().setSelectedSlot(endSwap);
            }
            endSwap = -1;
        });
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
