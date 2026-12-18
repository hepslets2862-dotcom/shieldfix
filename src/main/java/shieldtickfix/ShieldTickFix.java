package shieldtickfix;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

public class ShieldTickFix implements ClientModInitializer {

    private static final double MIN_FALL = 1.0;

    private static boolean prevMace = false;
    private static int prevSlot = -1;
    private static boolean armed = false;

    @Override
    public void onInitializeClient() {
        // next tick after the user swapped to a mace: simulate the click
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            LocalPlayer player = client.player;
            if (player == null) {
                prevMace = false;
                prevSlot = -1;
                armed = false;
                return;
            }
            if (armed) {
                armed = false;
                slam(client, player);
            }
        });

        // detect the user's swap to a mace
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            LocalPlayer player = client.player;
            if (player == null) return;
            boolean mace = player.getMainHandItem().is(Items.MACE);
            int slot = player.getInventory().getSelectedSlot();
            if (mace && (!prevMace || slot != prevSlot)) {
                armed = true;
            }
            prevMace = mace;
            prevSlot = slot;
        });
    }

    private static void slam(Minecraft mc, LocalPlayer player) {
        if (mc.gameMode == null || mc.level == null) return;
        if (!player.getMainHandItem().is(Items.MACE)) return;
        if (player.fallDistance < MIN_FALL) return;

        HitResult hr = mc.hitResult;
        if (hr instanceof EntityHitResult ehr && ehr.getEntity() != player) {
            mc.gameMode.attack(player, ehr.getEntity());
        }
        player.swing(InteractionHand.MAIN_HAND);
    }
}
