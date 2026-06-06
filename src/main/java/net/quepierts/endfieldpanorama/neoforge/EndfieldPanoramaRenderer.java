package net.quepierts.endfieldpanorama.neoforge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.vertex.*;
import net.minecraft.client.Minecraft;
import net.quepierts.endfieldpanorama.earlywindow.ResourceManager;
import net.quepierts.endfieldpanorama.earlywindow.audio.AudioManager;
import net.quepierts.endfieldpanorama.earlywindow.scene.RenderScene;
import org.jetbrains.annotations.NotNull;

public final class EndfieldPanoramaRenderer {

    /**
     * Hard cap on a single frame's scene-time advance (~100 ms). Absorbs the delta spike that
     * follows a one-off stall (notably the scene rebuild at the loading->title handoff), which
     * would otherwise lurch the BEGIN->TRANSITION blend into a broken pose for a moment.
     */
    public static final float MAX_DELTA = 0.1f;

    /**
     * Title-screen playback-speed trim. 1.0 = real time; lower = slower walk.
     * Tuned down slightly because the real-time title walk read a touch faster than the reference.
     */
    private static final float TITLE_SPEED = 0.9f;

    private static EndfieldPanoramaRenderer instance;

    private final RenderTarget  mainTarget;

    private float cachedPartialTick;

    private RenderScene scene;
    private ResourceManager manager;
    private AudioManager audioManager;

    private boolean triggered;
    private float triggerTimer;

    private EndfieldPanoramaRenderer() {
        Minecraft minecraft = Minecraft.getInstance();
        this.mainTarget         = minecraft.getMainRenderTarget();
    }

    public void setup(RenderScene scene, ResourceManager manager, AudioManager audioManager) {
        this.scene = scene;
        this.manager = manager;
        this.audioManager = audioManager;
    }

    public void update(float partialTick) {
        // Convert MC's realtime delta-ticks into scene seconds, clamp stall-induced spikes so the
        // animation can't jump into a broken pose, then apply the title playback-speed trim.
        float delta = Math.min(partialTick * 0.05f, MAX_DELTA);
        this.cachedPartialTick = delta * TITLE_SPEED;
    }

    public void renderScene() {
        var delta = this.cachedPartialTick;
        if (!triggered && this.triggerTimer > 0.0f) {
            this.triggerTimer -= delta;

            if (this.triggerTimer <= 0.0f) {
                this.triggered = true;
                this.scene.trigger();
                // Start the BGM crossfade in lock-step with the visual transition.
                if (this.audioManager != null) {
                    this.audioManager.startCrossfade(2.0f);
                }
            }
        }

        this.mainTarget.bindWrite(false);
        this.scene.render(delta, () -> this.mainTarget.bindWrite(false));

        VertexBuffer.unbind();

        if (this.audioManager != null) {
            this.audioManager.update(delta);
        }
    }

    public void resize(int width, int height) {
        if (this.scene != null) {
            this.scene.resize(width, height);
        }
    }

    public void destroy() {
        this.manager.free();
        if (this.audioManager != null) {
            this.audioManager.dispose();
            this.audioManager = null;
        }
    }

    public static void setup() {
        if (instance != null) {
            return;
        }

        instance = new EndfieldPanoramaRenderer();
    }

    @NotNull
    public static EndfieldPanoramaRenderer getInstance() {
        return instance;
    }

    public static boolean setuped() {
        return instance != null;
    }

    public void trigger() {
        this.triggerTimer = 1.0f;
    }

}
