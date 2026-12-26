package example.gamemod.mixin;

import io.github.janedi.runtime.Sb3Project;
import io.github.janedi.runtime.Vm;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Vm.class, remap = false)
public abstract class NudgeMixin {
    @Shadow
    @Final
    private Sb3Project project;

    @Inject(method = "step(F)V", at = @At("TAIL"))
    private void exampleNudge$afterStep(float delta, CallbackInfo callback) {
        for (Sb3Project.Target target : project.targets) {
            if (!target.isStage) {
                target.x += 1;
            }
        }
    }
}
