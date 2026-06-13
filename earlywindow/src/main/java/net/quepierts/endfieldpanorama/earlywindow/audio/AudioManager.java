package net.quepierts.endfieldpanorama.earlywindow.audio;

import net.quepierts.endfieldpanorama.earlywindow.EarlyResourceLoader;
import net.quepierts.endfieldpanorama.earlywindow.Resource;
import org.lwjgl.openal.AL;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.ALCCapabilities;
import org.lwjgl.stb.STBVorbis;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;

/**
 * Manages BGM playback via direct OpenAL.
 * Created during the earlywindow phase and survives the handoff to the main mod.
 *
 * <p>Lifecycle: {@code init() -> playLoading() -> startCrossfade() -> [title BGM looping] -> dispose()}.
 *
 * <p>Audio is strictly best-effort: any initialization or decode failure is logged and
 * disables playback, but never crashes the loading window. Once {@link #init()} has run,
 * {@link #isInitialized()} reports whether sound is actually available.
 *
 * <p><b>OpenAL context coexistence:</b> Minecraft's own sound engine creates a separate
 * OpenAL device/context and makes it the process-global current context while this overlay
 * is on screen. Every AL operation here therefore saves the currently-current context,
 * switches to our own, performs the work, and restores the previous one
 * (see {@link #withContext(Runnable)}), so we never disturb Minecraft's sound.
 */
public class AudioManager implements Resource {

    private static final Logger LOGGER = LoggerFactory.getLogger("EndfieldPanoramaAudio");

    private static final String LOADING_PATH = "audio/loading.ogg";
    private static final String TITLE_PATH = "audio/title.ogg";

    // OpenAL device and context
    private long device;
    private long context;

    // Two AL sources: loading BGM and title BGM
    private int loadingSource;
    private int titleSource;
    private int loadingBuffer;
    private int titleBuffer;

    // State
    private boolean initialized;
    private boolean handedOff;       // When true, free() becomes a no-op (Overlay owns the lifecycle)
    private boolean disposed;
    private float loadingVolume;
    private float titleVolume;

    private CrossfadeState crossfadeState = CrossfadeState.IDLE;
    private float crossfadeDuration;
    private float crossfadeElapsed;

    /** Initialize the OpenAL device/context, decode the OGG files, and create the AL sources. */
    public void init() {
        if (initialized || disposed) {
            return;
        }

        long previous = ALC10.alcGetCurrentContext();
        try {
            device = ALC10.alcOpenDevice((ByteBuffer) null);
            if (device == 0L) {
                throw new IllegalStateException("alcOpenDevice returned NULL");
            }

            ALCCapabilities alcCaps = ALC.createCapabilities(device);
            context = ALC10.alcCreateContext(device, (IntBuffer) null);
            if (context == 0L) {
                throw new IllegalStateException("alcCreateContext returned NULL");
            }

            ALC10.alcMakeContextCurrent(context);
            AL.createCapabilities(alcCaps);

            loadingBuffer = loadOgg(LOADING_PATH);
            titleBuffer = loadOgg(TITLE_PATH);

            loadingSource = createSource(loadingBuffer, 1.0f);
            titleSource = createSource(titleBuffer, 0.0f);

            loadingVolume = 1.0f;
            titleVolume = 0.0f;
            crossfadeState = CrossfadeState.IDLE;
            initialized = true;
            LOGGER.info("BGM audio initialized");
        } catch (Throwable t) {
            LOGGER.warn("Failed to initialize BGM audio; continuing without sound", t);
            deleteResources();
            // Detach our (possibly current) context before destroying it.
            ALC10.alcMakeContextCurrent(previous);
            if (context != 0L) {
                ALC10.alcDestroyContext(context);
                context = 0L;
            }
            if (device != 0L) {
                ALC10.alcCloseDevice(device);
                device = 0L;
            }
            initialized = false;
        } finally {
            ALC10.alcMakeContextCurrent(previous);
        }
    }

    /** Start playing the loading BGM (looping). No-op if audio is unavailable. */
    public void playLoading() {
        if (!initialized) {
            return;
        }
        withContext(() -> {
            AL10.alSourcef(loadingSource, AL10.AL_GAIN, 1.0f);
            AL10.alSourcePlay(loadingSource);
        });
    }

    /** Begin crossfading from the loading BGM to the title BGM over {@code duration} seconds. */
    public void startCrossfade(float duration) {
        if (!initialized || crossfadeState == CrossfadeState.FADING) {
            return;
        }
        this.crossfadeDuration = Math.max(duration, 0.0001f);
        this.crossfadeElapsed = 0f;
        this.crossfadeState = CrossfadeState.FADING;
        withContext(() -> {
            AL10.alSourcef(titleSource, AL10.AL_GAIN, 0.0f);
            AL10.alSourcePlay(titleSource);
        });
    }

    /** Call every frame: advances the crossfade and updates source volumes. */
    public void update(float delta) {
        if (!initialized || crossfadeState != CrossfadeState.FADING) {
            return;
        }

        crossfadeElapsed += delta;
        float t = Math.min(crossfadeElapsed / crossfadeDuration, 1.0f);

        // Smoothstep easing.
        float eased = t * t * (3f - 2f * t);

        loadingVolume = 1.0f - eased;
        titleVolume = eased;
        final boolean done = t >= 1.0f;

        withContext(() -> {
            AL10.alSourcef(loadingSource, AL10.AL_GAIN, loadingVolume);
            AL10.alSourcef(titleSource, AL10.AL_GAIN, titleVolume);
            if (done) {
                AL10.alSourceStop(loadingSource);
            }
        });

        if (done) {
            crossfadeState = CrossfadeState.DONE;
        }
    }

    /**
     * Transfer ownership away from earlywindow's {@code ResourceManager}.
     * Sets {@code handedOff = true} so {@link #free()} won't tear down the AL resources
     * when {@code window.close()} bulk-frees the registered resources. The caller takes
     * over the lifecycle.
     */
    public AudioManager handoff() {
        this.handedOff = true;
        return this;
    }

    /** Full cleanup: release AL sources, buffers, context, and device. Idempotent. */
    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;

        if (device == 0L && context == 0L) {
            initialized = false;
            return;
        }

        long previous = ALC10.alcGetCurrentContext();
        long ours = context;
        try {
            if (context != 0L) {
                ALC10.alcMakeContextCurrent(context);
            }
            deleteResources();
        } catch (Throwable t) {
            LOGGER.warn("Error releasing OpenAL resources", t);
        } finally {
            // Detach our context before destroying it.
            ALC10.alcMakeContextCurrent(0L);
            if (context != 0L) {
                ALC10.alcDestroyContext(context);
                context = 0L;
            }
            if (device != 0L) {
                ALC10.alcCloseDevice(device);
                device = 0L;
            }
            // Restore whatever context was current before, if it wasn't ours.
            if (previous != 0L && previous != ours) {
                ALC10.alcMakeContextCurrent(previous);
            }
            initialized = false;
        }
    }

    @Override
    public void free() {
        if (!handedOff) {
            dispose();
        }
    }

    public boolean isInitialized() {
        return initialized;
    }

    /**
     * Run an AL action with our context made current, restoring the previously-current
     * context afterwards so Minecraft's own OpenAL context is never left disturbed.
     */
    private void withContext(Runnable action) {
        long previous = ALC10.alcGetCurrentContext();
        boolean switched = previous != context;
        if (switched) {
            ALC10.alcMakeContextCurrent(context);
        }
        try {
            action.run();
        } finally {
            if (switched) {
                ALC10.alcMakeContextCurrent(previous);
            }
        }
    }

    /** Create a looping AL source bound to {@code buffer} with the given initial gain. */
    private int createSource(int buffer, float gain) {
        int source = AL10.alGenSources();
        AL10.alSourcei(source, AL10.AL_BUFFER, buffer);
        AL10.alSourcei(source, AL10.AL_LOOPING, AL10.AL_TRUE);
        AL10.alSourcef(source, AL10.AL_GAIN, gain);
        return source;
    }

    /** Delete the sources and buffers we own. Must be called with our context current. */
    private void deleteResources() {
        if (loadingSource != 0) {
            try {
                AL10.alSourceStop(loadingSource);
            } catch (Throwable ignored) {
            }
            AL10.alDeleteSources(loadingSource);
            loadingSource = 0;
        }
        if (titleSource != 0) {
            try {
                AL10.alSourceStop(titleSource);
            } catch (Throwable ignored) {
            }
            AL10.alDeleteSources(titleSource);
            titleSource = 0;
        }
        if (loadingBuffer != 0) {
            AL10.alDeleteBuffers(loadingBuffer);
            loadingBuffer = 0;
        }
        if (titleBuffer != 0) {
            AL10.alDeleteBuffers(titleBuffer);
            titleBuffer = 0;
        }
    }

    /** Decode an OGG Vorbis resource into a new AL buffer. Must be called with our context current. */
    private int loadOgg(String path) {
        byte[] bytes = EarlyResourceLoader.loadByteArray(path);
        if (bytes == null || bytes.length == 0) {
            throw new IllegalStateException("Audio resource missing or empty: " + path);
        }

        ByteBuffer fileBuffer = MemoryUtil.memAlloc(bytes.length);
        fileBuffer.put(bytes);
        fileBuffer.flip();

        ShortBuffer pcm = null;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer channels = stack.mallocInt(1);
            IntBuffer sampleRate = stack.mallocInt(1);

            pcm = STBVorbis.stb_vorbis_decode_memory(fileBuffer, channels, sampleRate);
            if (pcm == null) {
                throw new IllegalStateException("Failed to decode OGG (stb_vorbis): " + path);
            }

            int ch = channels.get(0);
            int sr = sampleRate.get(0);
            int format = (ch == 1) ? AL10.AL_FORMAT_MONO16 : AL10.AL_FORMAT_STEREO16;

            int buffer = AL10.alGenBuffers();
            AL10.alBufferData(buffer, format, pcm, sr);
            return buffer;
        } finally {
            if (pcm != null) {
                MemoryUtil.memFree(pcm);
            }
            MemoryUtil.memFree(fileBuffer);
        }
    }

    enum CrossfadeState {
        IDLE, FADING, DONE
    }
}
