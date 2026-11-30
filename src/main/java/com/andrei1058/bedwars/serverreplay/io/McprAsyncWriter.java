package com.andrei1058.bedwars.serverreplay.io;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.CRC32;
import java.util.zip.CheckedOutputStream;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 单线程异步 .mcpr 写入器：顺序落盘数据包帧并计算 CRC32，收尾时原子打包为 .mcpr 归档。
 */
public final class McprAsyncWriter {

    public static final String ENTRY_RECORDING = "recording.tmcpr";
    public static final String ENTRY_CRC32 = "recording.tmcpr.crc32";
    public static final String ENTRY_METADATA = "metaData.json";
    public static final String ENTRY_MARKERS = "markers.json";
    public static final String ENTRY_MODS = "mods.json";
    public static final String ENTRY_SERVER_META = "server_replay_meta.json";

    public static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final Logger logger;
    private final Path stagingDir;
    private final Path outputMcprPath;
    private final McprMetaData metaData;
    private final Map<String, Object> extraMeta;

    private final ExecutorService executor;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicLong rawBytesWritten = new AtomicLong(0L);
    private final AtomicLong framesWritten = new AtomicLong(0L);
    private final AtomicInteger markerCount = new AtomicInteger(0);

    private final Set<String> playerUuidSet = new LinkedHashSet<>();
    private final List<ReplayMarker> markers = new ArrayList<>();

    private DataOutputStream recordingOut;
    private CRC32 recordingCrc;
    private int lastTimestampMs = 0;

    public McprAsyncWriter(
            Logger logger,
            Path stagingDir,
            Path outputMcprPath,
            McprMetaData metaData,
            Map<String, Object> initialExtraMeta
    ) throws IOException {
        this.logger = logger;
        this.stagingDir = stagingDir;
        this.outputMcprPath = outputMcprPath;
        this.metaData = metaData;
        this.extraMeta = new LinkedHashMap<>(initialExtraMeta);

        Files.createDirectories(stagingDir);
        this.recordingCrc = new CRC32();
        OutputStream fileOut = Files.newOutputStream(stagingDir.resolve(ENTRY_RECORDING));
        BufferedOutputStream buffered = new BufferedOutputStream(fileOut, 64 * 1024);
        CheckedOutputStream checked = new CheckedOutputStream(buffered, this.recordingCrc);
        this.recordingOut = new DataOutputStream(checked);

        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "HMO-ServerReplay-Writer-" + stagingDir.getFileName());
            t.setDaemon(true);
            return t;
        });

        // 写入初始元数据与 mods.json，保证即使服务器崩溃也具备恢复上下文。
        this.executor.execute(this::writeInitialFilesSync);
    }

    private void writeInitialFilesSync() {
        try {
            writeUtf8(stagingDir.resolve(ENTRY_MODS), "{\"requiredMods\":[]}");
            writeUtf8(stagingDir.resolve(ENTRY_METADATA), GSON.toJson(metaData));
            writeUtf8(stagingDir.resolve(ENTRY_SERVER_META), GSON.toJson(extraMeta));
        } catch (IOException e) {
            logger.log(Level.WARNING, "写入初始回放元数据失败: " + stagingDir, e);
        }
    }

    /**
     * 异步写入一帧已序列化的数据包负载（调用方需保证 payload 不可变）。
     */
    public void writeFrame(int timestampMs, byte[] payload) {
        if (closed.get() || payload == null || payload.length == 0) {
            return;
        }
        executor.execute(() -> {
            if (recordingOut == null) {
                return;
            }
            try {
                int ts = Math.max(lastTimestampMs, Math.max(0, timestampMs));
                lastTimestampMs = ts;
                recordingOut.writeInt(ts);
                recordingOut.writeInt(payload.length);
                recordingOut.write(payload);
                rawBytesWritten.addAndGet(8L + payload.length);
                framesWritten.incrementAndGet();
            } catch (IOException e) {
                logger.log(Level.SEVERE, "写入录像帧失败: " + stagingDir, e);
            }
        });
    }

    /**
     * 登记对局中出现过的玩家 UUID，并同步刷新 metaData.json。
     */
    public void addPlayerUuid(UUID uuid) {
        if (closed.get() || uuid == null) {
            return;
        }
        String text = uuid.toString();
        executor.execute(() -> {
            if (playerUuidSet.add(text)) {
                metaData.setPlayers(playerUuidSet);
                try {
                    writeUtf8(stagingDir.resolve(ENTRY_METADATA), GSON.toJson(metaData));
                } catch (IOException e) {
                    logger.log(Level.WARNING, "刷新 metaData.json 玩家列表失败", e);
                }
            }
        });
    }

    /**
     * 追加一条 ReplayMod 时间轴书签，并刷新 markers.json。
     */
    public void addMarker(ReplayMarker marker) {
        if (closed.get() || marker == null) {
            return;
        }
        markerCount.incrementAndGet();
        executor.execute(() -> {
            markers.add(marker);
            try {
                writeUtf8(stagingDir.resolve(ENTRY_MARKERS), GSON.toJson(markers));
            } catch (IOException e) {
                logger.log(Level.WARNING, "写入 markers.json 失败", e);
            }
        });
    }

    /**
     * 追加或更新附加对局元数据（如胜方队伍、胜败名单）。
     */
    public void putExtraMeta(String key, Object value) {
        if (closed.get() || key == null) {
            return;
        }
        executor.execute(() -> {
            extraMeta.put(key, value);
            try {
                writeUtf8(stagingDir.resolve(ENTRY_SERVER_META), GSON.toJson(extraMeta));
            } catch (IOException e) {
                logger.log(Level.WARNING, "刷新 server_replay_meta.json 失败", e);
            }
        });
    }

    /**
     * 结束写入并按需将暂存目录原子打包为 .mcpr 文件。
     */
    public CompletableFuture<CloseResult> close(int finalDurationMs, boolean save) {
        if (!closed.compareAndSet(false, true)) {
            return CompletableFuture.completedFuture(CloseResult.alreadyClosed(outputMcprPath));
        }

        CompletableFuture<CloseResult> future = new CompletableFuture<>();
        executor.execute(() -> {
            try {
                if (recordingOut != null) {
                    recordingOut.flush();
                    recordingOut.close();
                    recordingOut = null;
                }

                if (!save) {
                    deleteRecursively(stagingDir);
                    future.complete(new CloseResult(false, null, 0L, 0, framesWritten.get(), null));
                    return;
                }

                int duration = Math.max(finalDurationMs, lastTimestampMs);
                metaData.setDuration(duration);
                metaData.setPlayers(playerUuidSet);
                extraMeta.put("durationMs", duration);
                extraMeta.put("frames", framesWritten.get());
                extraMeta.put("rawBytes", rawBytesWritten.get());
                extraMeta.put("savedAt", System.currentTimeMillis());

                writeUtf8(stagingDir.resolve(ENTRY_METADATA), GSON.toJson(metaData));
                writeUtf8(stagingDir.resolve(ENTRY_CRC32), Long.toString(recordingCrc.getValue()));
                writeUtf8(stagingDir.resolve(ENTRY_SERVER_META), GSON.toJson(extraMeta));
                if (!markers.isEmpty()) {
                    writeUtf8(stagingDir.resolve(ENTRY_MARKERS), GSON.toJson(markers));
                }

                Path finalPath = findUniqueOutputPath(outputMcprPath);
                Files.createDirectories(finalPath.getParent());
                Path tmpPath = finalPath.resolveSibling(finalPath.getFileName().toString() + ".tmp");

                packDirectoryToZip(stagingDir, tmpPath);
                Files.move(tmpPath, finalPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                long compressedSize = Files.size(finalPath);
                deleteRecursively(stagingDir);

                future.complete(new CloseResult(true, finalPath, compressedSize, duration, framesWritten.get(), null));
            } catch (Exception e) {
                logger.log(Level.SEVERE, "打包 .mcpr 录像失败，已保留暂存目录供恢复: " + stagingDir, e);
                future.complete(new CloseResult(false, null, 0L, finalDurationMs, framesWritten.get(), e));
            } finally {
                executor.shutdown();
            }
        });
        return future;
    }

    public boolean isClosed() {
        return closed.get();
    }

    public long getRawBytesWritten() {
        return rawBytesWritten.get();
    }

    public long getFramesWritten() {
        return framesWritten.get();
    }

    public int getMarkerCount() {
        return markerCount.get();
    }

    public Path getOutputMcprPath() {
        return outputMcprPath;
    }

    public Path getStagingDir() {
        return stagingDir;
    }

    public static void packDirectoryToZip(Path sourceDir, Path targetZip) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(targetZip), 64 * 1024))) {
            zos.setLevel(Deflater.DEFAULT_COMPRESSION);
            byte[] buffer = new byte[64 * 1024];
            List<Path> entries = new ArrayList<>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(sourceDir)) {
                for (Path p : stream) {
                    if (Files.isRegularFile(p)) {
                        entries.add(p);
                    }
                }
            }
            Collections.sort(entries);
            for (Path file : entries) {
                ZipEntry entry = new ZipEntry(file.getFileName().toString());
                zos.putNextEntry(entry);
                try (InputStream in = Files.newInputStream(file)) {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        zos.write(buffer, 0, read);
                    }
                }
                zos.closeEntry();
            }
        }
    }

    public static Path findUniqueOutputPath(Path desired) {
        if (!Files.exists(desired)) {
            return desired;
        }
        String fileName = desired.getFileName().toString();
        String base = fileName.endsWith(".mcpr") ? fileName.substring(0, fileName.length() - 5) : fileName;
        String ext = fileName.endsWith(".mcpr") ? ".mcpr" : "";
        Path parent = desired.getParent();
        for (int i = 1; i < 10_000; i++) {
            Path candidate = parent.resolve(base + "_" + i + ext);
            if (!Files.exists(candidate)) {
                return candidate;
            }
        }
        return parent.resolve(base + "_" + System.currentTimeMillis() + ext);
    }

    public static void writeUtf8(Path path, String content) throws IOException {
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
    }

    public static void deleteRecursively(Path path) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        try {
            if (Files.isDirectory(path)) {
                try (DirectoryStream<Path> stream = Files.newDirectoryStream(path)) {
                    for (Path child : stream) {
                        deleteRecursively(child);
                    }
                }
            }
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
        }
    }

    public static final class CloseResult {
        private final boolean saved;
        private final Path outputPath;
        private final long compressedSizeBytes;
        private final int durationMs;
        private final long frames;
        private final Throwable error;

        public CloseResult(boolean saved, Path outputPath, long compressedSizeBytes, int durationMs, long frames, Throwable error) {
            this.saved = saved;
            this.outputPath = outputPath;
            this.compressedSizeBytes = compressedSizeBytes;
            this.durationMs = durationMs;
            this.frames = frames;
            this.error = error;
        }

        public static CloseResult alreadyClosed(Path path) {
            return new CloseResult(false, path, 0L, 0, 0L, null);
        }

        public boolean isSaved() {
            return saved;
        }

        public Path getOutputPath() {
            return outputPath;
        }

        public long getCompressedSizeBytes() {
            return compressedSizeBytes;
        }

        public int getDurationMs() {
            return durationMs;
        }

        public long getFrames() {
            return frames;
        }

        public Throwable getError() {
            return error;
        }
    }
}
