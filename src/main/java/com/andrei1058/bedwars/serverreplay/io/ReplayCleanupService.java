package com.andrei1058.bedwars.serverreplay.io;

import com.andrei1058.bedwars.serverreplay.config.ReplayPluginConfig;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 录像过期清理服务：按配置定时删除超过保留时间的 .mcpr 文件。
 */
public final class ReplayCleanupService {

    private final Logger logger;
    private final ReplayPluginConfig config;

    public ReplayCleanupService(Logger logger, ReplayPluginConfig config) {
        this.logger = logger;
        this.config = config;
    }

    public int cleanupExpiredReplays() {
        long maxAgeMs = config.getDeleteReplaysAfterMillis();
        if (maxAgeMs <= 0L) {
            return 0;
        }
        Path root = config.getRecordingsDir();
        if (!Files.isDirectory(root)) {
            return 0;
        }

        Path stagingRoot = config.getStagingDir();
        long cutoff = System.currentTimeMillis() - maxAgeMs;
        AtomicInteger deleted = new AtomicInteger(0);

        try {
            Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (dir.equals(stagingRoot)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (!file.getFileName().toString().endsWith(".mcpr")) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (attrs.lastModifiedTime().toMillis() < cutoff) {
                        try {
                            Files.deleteIfExists(file);
                            deleted.incrementAndGet();
                            if (config.isLogDeletedReplays()) {
                                logger.info("已清理过期录像: " + file);
                            }
                        } catch (IOException e) {
                            logger.log(Level.WARNING, "删除过期录像失败: " + file, e);
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            logger.log(Level.WARNING, "扫描过期录像失败: " + root, e);
        }

        return deleted.get();
    }
}
