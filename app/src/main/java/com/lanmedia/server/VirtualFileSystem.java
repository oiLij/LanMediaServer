package com.lanmedia.server;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class VirtualFileSystem {

    public static final class MountPreview {
        public final String displayName;
        public final String path;
        public final boolean accessible;

        public MountPreview(String displayName, String path, boolean accessible) {
            this.displayName = displayName;
            this.path = path;
            this.accessible = accessible;
        }
    }

    public static final class Entry {
        public final String displayName;
        public final String virtualPath;
        public final boolean isDirectory;
        public final long size;
        public final long lastModified;
        public final File realFile;

        public Entry(
                String displayName,
                String virtualPath,
                boolean isDirectory,
                long size,
                long lastModified,
                File realFile
        ) {
            this.displayName = displayName;
            this.virtualPath = virtualPath;
            this.isDirectory = isDirectory;
            this.size = size;
            this.lastModified = lastModified;
            this.realFile = realFile;
        }
    }

    private final Map<String, File> mounts = new LinkedHashMap<>();
    private final List<String> warnings = new ArrayList<>();

    public VirtualFileSystem(List<String> configuredPaths) {
        if (configuredPaths == null || configuredPaths.isEmpty()) {
            warnings.add("No shared folders configured. Virtual root is empty.");
            return;
        }
        for (String rawPath : configuredPaths) {
            if (rawPath == null || rawPath.trim().isEmpty()) {
                continue;
            }
            File dir = new File(rawPath.trim());
            if (!dir.exists() || !dir.isDirectory() || !dir.canRead()) {
                warnings.add("Skipped inaccessible folder: " + rawPath);
                continue;
            }
            try {
                File canonicalDir = dir.getCanonicalFile();
                String baseName = resolveBaseName(canonicalDir);
                String uniqueName = uniqueDisplayName(mounts.keySet(), baseName);
                mounts.put(uniqueName, canonicalDir);
            } catch (IOException e) {
                warnings.add("Skipped invalid folder path: " + rawPath);
            }
        }
    }

    public static List<MountPreview> previewMounts(List<String> configuredPaths) {
        if (configuredPaths == null || configuredPaths.isEmpty()) {
            return Collections.emptyList();
        }
        List<MountPreview> previews = new ArrayList<>();
        Set<String> usedNames = new HashSet<>();
        for (String rawPath : configuredPaths) {
            if (rawPath == null || rawPath.trim().isEmpty()) {
                continue;
            }
            String trimmed = rawPath.trim();
            File dir = new File(trimmed);
            boolean accessible = dir.exists() && dir.isDirectory() && dir.canRead();
            File effective = dir;
            if (accessible) {
                try {
                    effective = dir.getCanonicalFile();
                } catch (IOException e) {
                    accessible = false;
                }
            }
            String baseName = resolveBaseName(effective);
            String displayName = uniqueDisplayName(usedNames, baseName);
            usedNames.add(displayName);
            previews.add(new MountPreview(displayName, trimmed, accessible));
        }
        return previews;
    }

    public List<String> getWarnings() {
        return Collections.unmodifiableList(warnings);
    }

    public String normalizePath(String cwd, String rawArg) {
        String combined;
        if (rawArg == null || rawArg.trim().isEmpty()) {
            combined = cwd;
        } else {
            String cleaned = rawArg.trim().replace('\\', '/');
            if (cleaned.startsWith("/")) {
                combined = cleaned;
            } else {
                combined = cwd.endsWith("/") ? (cwd + cleaned) : (cwd + "/" + cleaned);
            }
        }

        Deque<String> stack = new ArrayDeque<>();
        for (String part : combined.split("/")) {
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                if (!stack.isEmpty()) {
                    stack.removeLast();
                }
            } else {
                stack.addLast(part);
            }
        }

        if (stack.isEmpty()) {
            return "/";
        }
        StringBuilder sb = new StringBuilder();
        for (String segment : stack) {
            sb.append('/').append(segment);
        }
        return sb.toString();
    }

    public Entry resolve(String virtualPath) {
        String norm = normalizePath("/", virtualPath);
        if ("/".equals(norm)) {
            return new Entry("", "/", true, 0L, System.currentTimeMillis(), null);
        }

        String stripped = norm.substring(1);
        int slash = stripped.indexOf('/');
        String mountName = (slash == -1) ? stripped : stripped.substring(0, slash);
        String relPath = (slash == -1) ? "" : stripped.substring(slash + 1);

        File mountRoot = mounts.get(mountName);
        if (mountRoot == null || !mountRoot.exists() || !mountRoot.isDirectory()) {
            return null;
        }

        File target = relPath.isEmpty() ? mountRoot : new File(mountRoot, relPath);
        try {
            File canonicalTarget = target.getCanonicalFile();
            String rootPath = mountRoot.getPath();
            String targetPath = canonicalTarget.getPath();
            if (!targetPath.equals(rootPath) && !targetPath.startsWith(rootPath + File.separator)) {
                return null;
            }
            if (!canonicalTarget.exists() || !canonicalTarget.canRead()) {
                return null;
            }
            String displayName = relPath.isEmpty() ? mountName : canonicalTarget.getName();
            boolean isDir = canonicalTarget.isDirectory();
            long size = isDir ? 0L : canonicalTarget.length();
            return new Entry(displayName, norm, isDir, size, canonicalTarget.lastModified(), canonicalTarget);
        } catch (IOException e) {
            return null;
        }
    }

    public List<Entry> listChildren(String virtualDirPath) {
        String norm = normalizePath("/", virtualDirPath);
        if ("/".equals(norm)) {
            List<Entry> rootEntries = new ArrayList<>();
            for (Map.Entry<String, File> mount : mounts.entrySet()) {
                File dir = mount.getValue();
                if (dir.exists() && dir.isDirectory() && dir.canRead()) {
                    rootEntries.add(new Entry(
                            mount.getKey(),
                            "/" + mount.getKey(),
                            true,
                            0L,
                            dir.lastModified(),
                            dir
                    ));
                }
            }
            return rootEntries;
        }

        Entry dirEntry = resolve(norm);
        if (dirEntry == null || !dirEntry.isDirectory || dirEntry.realFile == null) {
            return null;
        }

        File[] files = dirEntry.realFile.listFiles();
        if (files == null) {
            return Collections.emptyList();
        }
        Arrays.sort(files, Comparator
                .comparing(File::isFile)
                .thenComparing(f -> f.getName().toLowerCase()));

        List<Entry> children = new ArrayList<>(files.length);
        for (File child : files) {
            if (!child.canRead()) {
                continue;
            }
            String childPath = norm + "/" + child.getName();
            Entry resolved = resolve(childPath);
            if (resolved != null) {
                children.add(resolved);
            }
        }
        return children;
    }

    private static String resolveBaseName(File dir) {
        String baseName = dir.getName();
        if (baseName == null || baseName.trim().isEmpty()) {
            return "Storage";
        }
        return baseName;
    }

    private static String uniqueDisplayName(Set<String> usedNames, String baseName) {
        if (!usedNames.contains(baseName)) {
            return baseName;
        }
        int suffix = 2;
        while (usedNames.contains(baseName + " (" + suffix + ")")) {
            suffix++;
        }
        return baseName + " (" + suffix + ")";
    }
}
