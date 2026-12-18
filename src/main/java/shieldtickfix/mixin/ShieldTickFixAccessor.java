package shieldtickfix.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Minecraft.class)
public interface ShieldTickFixMinecraftAccessor {
    @Accessor("missTime")
    void shieldtickfix$setMissTime(int value);
}
