package com.mekki.exynos2200.worker;

import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Map;
import java.util.Objects;

final class FrequencyArtifactStamp {
    private final Path path;
    private final String key;
    private final long size;
    private final FileTime modified;
    private final FileTime changed;
    private final boolean digestReusable;

    FrequencyArtifactStamp(Path canonicalPath, BasicFileAttributes attributes) {
        path = canonicalPath;
        key = String.valueOf(attributes.fileKey());
        size = attributes.size();
        modified = attributes.lastModifiedTime();
        changed = null;
        digestReusable = false;
    }

    private FrequencyArtifactStamp(Path canonicalPath, Map<String, Object> attributes) {
        path = canonicalPath;
        Object fileKey = attributes.get("fileKey");
        key = String.valueOf(fileKey);
        size = (Long) attributes.get("size");
        modified = (FileTime) attributes.get("lastModifiedTime");
        changed = (FileTime) attributes.get("ctime");
        digestReusable = fileKey != null && changed != null && Boolean.TRUE.equals(attributes.get("isRegularFile"));
    }

    static FrequencyArtifactStamp capture(Path file) throws Exception {
        Path canonical = file.toRealPath();
        try {
            return new FrequencyArtifactStamp(canonical, Files.readAttributes(canonical,
                    "unix:fileKey,size,lastModifiedTime,ctime,isRegularFile"));
        } catch (UnsupportedOperationException unavailable) {
            return new FrequencyArtifactStamp(canonical, Files.readAttributes(canonical, BasicFileAttributes.class));
        }
    }

    boolean canReuseDigest() { return digestReusable; }

    boolean same(FrequencyArtifactStamp other) {
        return other != null && path.equals(other.path) && key.equals(other.key) &&
                size == other.size && Objects.equals(modified, other.modified) &&
                Objects.equals(changed, other.changed);
    }
}
