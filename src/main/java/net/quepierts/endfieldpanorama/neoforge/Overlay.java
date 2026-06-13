package net.quepierts.endfieldpanorama.neoforge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import lombok.Getter;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.server.packs.resources.ReloadInstance;
import net.quepierts.endfieldpanorama.earlywindow.EndfieldEarlyWindow;
import net.quepierts.endfieldpanorama.earlywindow.ResourceManager;
import net.quepierts.endfieldpanorama.earlywindow.audio.AudioManager;
import net.quepierts.endfieldpanorama.earlywindow.scene.RenderScene;
import org.jetbrains.annotations.NotNull;

import java.util.Optional;
import java.util.function.Consumer;

@SuppressWarnings("unused")
public final class Overlay extends LoadingOverlay {

    private final ResourceManager   manager;
    private RenderScene             scene;
    private EndfieldEarlyWindow     window;
    private AudioManager            audioManager;

    private long fadeOutStart = -1L;
    private boolean triggered = false;

    public Overlay(
            Minecraft minecraft,
            ReloadInstance reload,
            Consumer<Optional<Throwable>> onFinish,
            boolean fadeIn,
            EndfieldEarlyWindow window
    ) {
        super(minecraft, reload, onFinish, fadeIn);
        this.window = window;
        this.manager = new ResourceManager();
    }

    @Override
    public void render(@NotNull GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        super.render(guiGraphics, mouseX, mouseY, partialTick);

        if (this.scene == null) {
            var scene = window.getScene().duplicate(manager);
            // Take ownership of the audio so window.close() (which bulk-frees registered
            // resources) won't tear it down. Bracketed context switches inside AudioManager
            // keep us from disturbing Minecraft's own OpenAL context, so no rebind is needed.
            AudioManager audio = window.getAudioManager();
            this.audioManager = audio != null ? audio.handoff() : null;
            window.close();
            this.window = null;
            this.scene = scene;
            EndfieldPanoramaRenderer.getInstance().setup(scene, manager, this.audioManager);
        }

        RenderTarget target = Minecraft.getInstance().getMainRenderTarget();
        // Clamp the per-frame delta: the first frame here runs the heavy scene rebuild
        // (window.getScene().duplicate), so the following frame's partialTick can spike and
        // jerk the animation. No title-speed trim during loading — that applies on the title only.
        float delta = Math.min(partialTick * 0.05f, EndfieldPanoramaRenderer.MAX_DELTA);
        this.scene.render(delta, () -> target.bindWrite(false));

        if (this.audioManager != null) {
            this.audioManager.update(delta);
        }

        long millis = Util.getMillis();
        if (this.fadeOutStart == -1L && !this.triggered) {
            this.fadeOutStart = millis;
        }
        float fadeOutTimer = this.fadeOutStart > -1L ? (float) (millis - this.fadeOutStart) / 1000.0F : -1.0F;

        if (!this.triggered && fadeOutTimer > 2.0f) {
            this.triggered = true;
            // Arms the visual transition; the BGM crossfade is started in lock-step with it
            // by EndfieldPanoramaRenderer when scene.trigger() actually fires.
            EndfieldPanoramaRenderer.getInstance().trigger();
        }
    }


}
