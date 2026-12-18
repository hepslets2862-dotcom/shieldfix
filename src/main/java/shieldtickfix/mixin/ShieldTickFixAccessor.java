package shieldtickfix.mixin;

import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(KeyMapping.class)
public interface ShieldTickFixAccessor {
    @Accessor("clickCount")
    int shieldtickfix$getClickCount();

    @Accessor("clickCount")
    void shieldtickfix$setClickCount(int value);
}
