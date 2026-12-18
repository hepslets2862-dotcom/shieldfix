package shieldtickfix;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

public class ShieldTickFix implements ClientModInitializer {

    private static final double MIN_FALL = 1.0;

    private static int tickCounter = 0;
    private static int lastAttackTick = -1;
    private static int slotAtStart = 0;
    private static int pendingSlot = -1;
    private static int pendingClicks = 0;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            tickCounter++;
            LocalPlayer player = client.player;
            if (player == null) {
                pendingSlot = -1;
                pendingClicks = 0;
                return;
            }

            // apply the swap that was held back
            if (pendingSlot >= 0) {
                player.getInventory().setSelectedSlot(pendingSlot);
                pendingSlot = -1;
            }
            slotAtStart = player.getInventory().getSelectedSlot();

            // replay one held-back click per tick
            if (pendingClicks > 0 && client.gameMode != null) {
                pendingClicks--;
                click(client, player);
                lastAttackTick = tickCounter;
            }
        });
    }

    /** Called from the mixin on every attack click. true = cancel this click. */
    public static boolean onAttackClick() {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null) return false;
        if (player.fallDistance < MIN_FALL) return false;

        // a second click in the same tick: hold it back to the next tick
        if (lastAttackTick == tickCounter) {
            if (pendingClicks < 2) pendingClicks++;
            return true;
        }

        // first click this tick: if a swap was processed before it, hold the swap back
        int cur = player.getInventory().getSelectedSlot();
        if (cur != slotAtStart) {
            pendingSlot = cur;
            player.getInventory().setSelectedSlot(slotAtStart);
        }
        lastAttackTick = tickCounter;
        return false;
    }

    private static void click(Minecraft mc, LocalPlayer player) {
        HitResult hr = mc.hitResult;
        if (hr instanceof EntityHitResult ehr && ehr.getEntity() != player) {
            mc.gameMode.attack(player, ehr.getEntity());
        }
        player.swing(InteractionHand.MAIN_HAND);
    }
}
