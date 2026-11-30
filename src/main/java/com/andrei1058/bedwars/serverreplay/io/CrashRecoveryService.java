package com.andrei1058.bedwars.serverreplay.io;

import com.andrei1058.bedwars.serverreplay.config.ReplayPluginConfig;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.CRC32;

/**
 * 崩溃恢复服务：启动时扫描 .staging 目录，截断受损尾帧并打包为可播放的 .mcpr 归档。
 */
public final class CrashRecoveryService {

    private static final int MAX_SINGLE_PACKET_BYTES = 16 * 1024 * 1024;

    private final Logger logger;
    private final ReplayPluginConfig config;

    public CrashRecoveryService(Logger logger, ReplayPluginConfig config) {
        this.logger = logger;
        this.config = config;
    }

    public int recoverPendingRecordings() {
        if (!config.isRecoverUnsavedReplays()) {
            return 0;
        }
        Path stagingRoot = config.getStagingDir();
        if (!Files.isDirectory(stagingRoot)) {
            return 0;
        }

        int recoveredCount = 0;
        try (DirectoryStream<Path> dirs = Files.newDirectoryStream(stagingRoot)) {
            for (Path dir : dirs) {
                if (!Files.isDirectory(dir)) {
                    continue;
                }
                if (recoverDirectory(dir)) {
                    recoveredCount++;
                }
            }
        } catch (IOException e) {
            logger.log(Level.WARNING, "扫描未保存暂存录像目录失败: " + stagingRoot, e);
        }
        return recoveredCount;
    }

    private boolean recoverDirectory(Path dir) {
        Path recordingFile = dir.resolve(McprAsyncWriter.ENTRY_RECORDING);
        if (!Files.isRegularFile(recordingFile)) {
            McprAsyncWriter.deleteRecursively(dir);
            return false;
        }

        try {
            ScanResult scan = scanAndRepairRecording(recordingFile);
            if (scan.validFrames <= 0 || scan.validBytes <= 0) {
                logger.info("丢弃无有效帧的残留暂存目录: " + dir.getFileName());
                McprAsyncWriter.deleteRecursively(dir);
                return false;
            }

            // 若存在截断尾帧，先裁剪文件至最后一个完整帧边界。
            long originalSize = Files.size(recordingFile);
            if (scan.validBytes < originalSize) {
                try (FileChannel channel = FileChannel.open(recordingFile, StandardOpenOption.WRITE)) {
                    channel.truncate(scan.validBytes);
                }
            }

            McprAsyncWriter.writeUtf8(dir.resolve(McprAsyncWriter.ENTRY_CRC32), Long.toString(scan.crc32));

            Path metaPath = dir.resolve(McprAsyncWriter.ENTRY_METADATA);
            McprMetaData meta = readOrCreateMeta(metaPath);
            meta.setDuration(scan.lastTimestampMs);
            McprAsyncWriter.writeUtf8(metaPath, McprAsyncWriter.GSON.toJson(meta));

            Path modsPath = dir.resolve(McprAsyncWriter.ENTRY_MODS);
            if (!Files.exists(modsPath)) {
                McprAsyncWriter.writeUtf8(modsPath, "{\"requiredMods\":[]}");
            }

            Path recoveredDir = config.getRecordingsDir().resolve("recovered");
            Files.createDirectories(recoveredDir);
            Path target = McprAsyncWriter.findUniqueOutputPath(
                    recoveredDir.resolve(dir.getFileName().toString() + "_recovered.mcpr")
            );
            Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
            McprAsyncWriter.packDirectoryToZip(dir, tmp);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            McprAsyncWriter.deleteRecursively(dir);

            logger.info("已恢复未正常封口的录像: " + target + "（有效帧: " + scan.validFrames + ", 时长: " + (scan.lastTimestampMs / 1000.0) + "s）");
            return true;
        } catch (Exception e) {
            logger.log(Level.WARNING, "恢复暂存录像失败: " + dir, e);
            return false;
        }
    }

    private McprMetaData readOrCreateMeta(Path metaPath) {
        if (Files.isRegularFile(metaPath)) {
            try {
                String raw = new String(Files.readAllBytes(metaPath), StandardCharsets.UTF_8);
                McprMetaData parsed = McprAsyncWriter.GSON.fromJson(raw, McprMetaData.class);
                if (parsed != null) {
                    return parsed;
                }
            } catch (Exception ignored) {
            }
        }
        return new McprMetaData(
                config.getServerName(),
                config.getServerName(),
                config.getMcVersion(),
                "HMO-Bedwars-ServerReplay (recovered)",
                System.currentTimeMillis()
        );
    }

    private ScanResult scanAndRepairRecording(Path recordingFile) throws IOException {
        CRC32 crc = new CRC32();
        long validBytes = 0L;
        long validFrames = 0L;
        int lastTs = 0;

        ByteBuffer headerBuf = ByteBuffer.allocate(8);
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(recordingFile), 64 * 1024))) {
            while (true) {
                int ts;
                int len;
                try {
                    ts = in.readInt();
                    len = in.readInt();
                } catch (EOFException eof) {
                    break;
                }
                if (ts < 0 || len <= 0 || len > MAX_SINGLE_PACKET_BYTES) {
                    break;
                }
                byte[] payload = new byte[len];
                try {
                    in.readFully(payload);
                } catch (EOFException eof) {
                    break;
                }

                headerBuf.clear();
                headerBuf.putInt(ts).putInt(len);
                crc.update(headerBuf.array(), 0, 8);
                crc.update(payload, 0, len);

                validBytes += 8L + len;
                validFrames++;
                if (ts > lastTs) {
                    lastTs = ts;
                }
            }
        }
        return new ScanResult(validBytes, validFrames, lastTs, crc.getValue());
    }

    private static final class ScanResult {
        final long validBytes;
        final long validFrames;
        final int lastTimestampMs;
        final long crc32;

        ScanResult(long validBytes, long validFrames, int lastTimestampMs, long crc32) {
            this.validBytes = validBytes;
            this.validFrames = validFrames;
            this.lastTimestampMs = lastTimestampMs;
            this.crc32 = crc32;
        }
    }
}
