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
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class VirtualFileSystem {

    public static final class ContentFilter {
        public static final ContentFilter ALLOW_ALL = new ContentFilter(true, true, true, true);

        private static final Set<String> VIDEO_AND_SUBTITLE_EXTENSIONS = new HashSet<>(Arrays.asList(
                ".mp4", ".mkv", ".avi", ".mov", ".webm", ".m4v", ".ts", ".m2ts",
                ".flv", ".wmv", ".3gp", ".mpg", ".mpeg",
                ".srt", ".vtt", ".ass", ".ssa", ".sub", ".idx"
        ));

        private static final Set<String> MUSIC_AND_LYRICS_EXTENSIONS = new HashSet<>(Arrays.asList(
                ".mp3", ".flac", ".wav", ".aac", ".m4a", ".ogg", ".opus",
                ".wma", ".alac", ".aiff",
                ".lrc"
        ));

        private static final Set<String> PICTURE_EXTENSIONS = new HashSet<>(Arrays.asList(
                ".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif", ".avif"
        ));

        public final boolean showVideos;
        public final boolean showMusic;
        public final boolean showPictures;
        public final boolean showOther;
        private final boolean allowAll;

        public ContentFilter(boolean showVideos, boolean showMusic, boolean showPictures, boolean showOther) {
            this.showVideos = showVideos;
            this.showMusic = showMusic;
            this.showPictures = showPictures;
            this.showOther = showOther;
            this.allowAll = showVideos && showMusic && showPictures && showOther;
        }

        public boolean isAllowAll() {
            return allowAll;
        }

        public boolean matchesFile(String fileName) {
            if (allowAll) {
                return true;
            }
            if (fileName == null || fileName.isEmpty() || fileName.startsWith(".")) {
                return false;
            }
            String ext = extractExtension(fileName);
            if (VIDEO_AND_SUBTITLE_EXTENSIONS.contains(ext)) {
                return showVideos;
            }
            if (MUSIC_AND_LYRICS_EXTENSIONS.contains(ext)) {
                return showMusic;
            }
            if (PICTURE_EXTENSIONS.contains(ext)) {
                return showPictures;
            }
            return showOther;
        }

        public List<Entry> filterEntries(List<Entry> entries, boolean isRootListing) {
            if (allowAll || entries == null || entries.isEmpty()) {
                return entries;
            }
            List<Entry> filtered = new ArrayList<>(entries.size());
            for (Entry entry : entries) {
                if (entry.isDirectory) {
                    if (!isRootListing && entry.displayName.startsWith(".")) {
                        continue;
                    }
                    if (hasMatchingFile(entry.realFile)) {
                        filtered.add(entry);
                    }
                } else if (matchesFile(entry.displayName)) {
                    filtered.add(entry);
                }
            }
            return filtered;
        }

        public boolean hasMatchingFile(File dir) {
            if (allowAll) {
                return true;
            }
            if (dir == null || !dir.isDirectory() || !dir.canRead()) {
                return false;
            }
            Deque<File> stack = new ArrayDeque<>();
            Set<String> visited = new HashSet<>();
            stack.push(dir);
            while (!stack.isEmpty()) {
                File current = stack.pop();
                String canonical;
                try {
                    canonical = current.getCanonicalPath();
                } catch (IOException e) {
                    continue;
                }
                if (!visited.add(canonical)) {
                    continue;
                }
                File[] children = current.listFiles();
                if (children == null) {
                    continue;
                }
                for (File child : children) {
                    String name = child.getName();
                    if (name.startsWith(".")) {
                        continue;
                    }
                    if (child.isFile()) {
                        if (child.canRead() && matchesFile(name)) {
                            return true;
                        }
                    } else if (child.isDirectory() && child.canRead()) {
                        stack.push(child);
                    }
                }
            }
            return false;
        }

        private static String extractExtension(String name) {
            int dot = name.lastIndexOf('.');
            if (dot <= 0 || dot == name.length() - 1) {
                return "";
            }
            return name.substring(dot).toLowerCase(Locale.US);
        }
    }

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
