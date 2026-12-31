package io.github.janedi.runtime;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.audio.Sound;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * 音频设备：按 md5ext 缓存 libGDX Sound，资产字节首次播放时落到临时文件。
 * 无 GL/音频后端（headless 测试、--headless）时降级为 no-op，play 返回 -1。
 */
public final class SoundPlayer {
    private static final Path CACHE_DIRECTORY = Path.of(
        System.getProperty("java.io.tmpdir"), "javedi-sound-cache");
    private final Map<String, Sound> cache = new HashMap<>();
    private final Map<String, Path> files = new HashMap<>();

    /** 播放并返回时长（毫秒，来自声音元数据）；失败返回 -1。 */
    public long play(Sb3Project.Target target, Sb3Project.Sound sound) {
        if (sound == null || !audioAvailable()) return -1;
        Sound gdx = sound(sound);
        if (gdx == null) return -1;
        float volume = Double.isFinite(target.volume)
            ? (float) Math.max(0, Math.min(100, target.volume)) / 100f : 1f;
        gdx.play(volume);
        return sound.durationMs();
    }

    public void stopAll() {
        if (!audioAvailable()) return;
        for (Sound sound : cache.values()) {
            sound.stop();
        }
    }

    private boolean audioAvailable() {
        try {
            return Gdx.app != null && Gdx.audio != null;
        } catch (Throwable error) {
            return false;
        }
    }

    private Sound sound(Sb3Project.Sound sound) {
        String key = sound.md5ext;
        Sound cached = cache.get(key);
        if (cached != null) return cached;
        try {
            Path file = fileFor(sound);
            if (file == null) return null;
            Sound created = Gdx.audio.newSound(Gdx.files.absolute(file.toString()));
            cache.put(key, created);
            return created;
        } catch (Throwable error) {
            return null;
        }
    }

    private Path fileFor(Sb3Project.Sound sound) {
        Path cached = files.get(sound.md5ext);
        if (cached != null) return cached;
        try {
            byte[] bytes = projectAsset(sound);
            if (bytes == null) return null;
            Files.createDirectories(CACHE_DIRECTORY);
            Path file = CACHE_DIRECTORY.resolve(sound.md5ext);
            Files.write(file, bytes);
            file.toFile().deleteOnExit();
            files.put(sound.md5ext, file);
            return file;
        } catch (IOException error) {
            return null;
        }
    }

    private byte[] projectAsset(Sb3Project.Sound sound) {
        if (assetOf != null) return assetOf.apply(sound.md5ext);
        return null;
    }

    private final java.util.function.Function<String, byte[]> assetOf;

    public SoundPlayer(java.util.function.Function<String, byte[]> assetOf) {
        this.assetOf = assetOf;
    }
}
