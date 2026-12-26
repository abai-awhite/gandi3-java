package org.javedi.probe.mod;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "org.javedi.probe.fixture.Dummy", remap = false)
public abstract class HelloMixin {
    @Inject(method = "step()Ljava/lang/String;", at = @At("RETURN"), cancellable = true, require = 1)
    private void helloMixin(CallbackInfoReturnable<String> callback) {
        callback.setReturnValue(callback.getReturnValue().replace("Hello Java", "Hello Mixin"));
    }
}
