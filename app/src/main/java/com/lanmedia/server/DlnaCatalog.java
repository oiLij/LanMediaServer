package com.lanmedia.server;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class DlnaCatalog {

    public static final String ROOT_ID = "0";
    public static final String ROOT_PARENT_ID = "-1";

    public static final String CLASS_CONTAINER = "object.container.storageFolder";
    public static final String CLASS_VIDEO = "object.item.videoItem";
    public static final String CLASS_AUDIO = "object.item.audioItem.musicTrack";
    public static final String CLASS_IMAGE = "object.item.imageItem.photo";

    private static final Map<String, MediaSpec> EXTENSION_MAP = new HashMap<>();
    private static final List<String> SUPPORTED_MIME_TYPES;

    static {
        // Video
        register("mkv", "video/x-matroska", CLASS_VIDEO);
        register("mp4", "video/mp4", CLASS_VIDEO);
        register("webm", "video/webm", CLASS_VIDEO);
        register("avi", "video/x-msvideo", CLASS_VIDEO);
        register("mov", "video/quicktime", CLASS_VIDEO);
        register("ts", "video/mp2t", CLASS_VIDEO);
        register("m2ts", "video/mp2t", CLASS_VIDEO);
        register("m4v", "video/mp4", CLASS_VIDEO);
        register("flv", "video/x-flv", CLASS_VIDEO);

        // Audio
        register("flac", "audio/flac", CLASS_AUDIO);
        register("mp3", "audio/mpeg", CLASS_AUDIO);
        register("m4a", "audio/mp4", CLASS_AUDIO);
        register("aac", "audio/aac", CLASS_AUDIO);
        register("ogg", "audio/ogg", CLASS_AUDIO);
        register("opus", "audio/opus", CLASS_AUDIO);
        register("wav", "audio/wav", CLASS_AUDIO);

        // Image
        register("jpg", "image/jpeg", CLASS_IMAGE);
        register("jpeg", "image/jpeg", CLASS_IMAGE);
        register("png", "image/png", CLASS_IMAGE);
        register("webp", "image/webp", CLASS_IMAGE);

        List<String> uniqueMimes = new ArrayList<>();
        for (MediaSpec spec : EXTENSION_MAP.values()) {
            if (!uniqueMimes.contains(spec.mimeType)) {
                uniqueMimes.add(spec.mimeType);
            }
        }
        uniqueMimes.add("text/srt");
        uniqueMimes.add("text/vtt");
        Collections.sort(uniqueMimes);
        SUPPORTED_MIME_TYPES = Collections.unmodifiableList(uniqueMimes);
    }

    private static void register(String ext, String mimeType, String upnpClass) {
        EXTENSION_MAP.put(ext, new MediaSpec(mimeType, upnpClass));
    }

    public static final class MediaSpec {
        public final String mimeType;
        public final String upnpClass;

        MediaSpec(String mimeType, String upnpClass) {
            this.mimeType = mimeType;
            this.upnpClass = upnpClass;
        }
    }

    public static final class SubtitleInfo {
        public final VirtualFileSystem.Entry entry;
        public final String extension;
        public final String mimeType;

        SubtitleInfo(VirtualFileSystem.Entry entry, String extension, String mimeType) {
            this.entry = entry;
            this.extension = extension;
            this.mimeType = mimeType;
        }
    }

    public static final class CatalogItem {
        public final String id;
        public final String parentId;
        public final String title;
        public final String virtualPath;
        public final boolean isContainer;
        public final String upnpClass;
        public final String mimeType;
        public final VirtualFileSystem.Entry entry;
        public final SubtitleInfo subtitle;

        CatalogItem(
                String id,
                String parentId,
                String title,
                String virtualPath,
                boolean isContainer,
                String upnpClass,
                String mimeType,
                VirtualFileSystem.Entry entry,
                SubtitleInfo subtitle
        ) {
            this.id = id;
            this.parentId = parentId;
            this.title = title;
            this.virtualPath = virtualPath;
            this.isContainer = isContainer;
            this.upnpClass = upnpClass;
            this.mimeType = mimeType;
            this.entry = entry;
            this.subtitle = subtitle;
        }

        public boolean isVideo() {
            return CLASS_VIDEO.equals(upnpClass);
        }
    }

    private final VirtualFileSystem vfs;

    public DlnaCatalog(VirtualFileSystem vfs) {
        this.vfs = vfs;
    }

    public static List<String> getSupportedMimeTypes() {
        return SUPPORTED_MIME_TYPES;
    }

    public String pathToObjectId(String virtualPath) {
        String norm = vfs.normalizePath("/", virtualPath);
        if ("/".equals(norm)) {
            return ROOT_ID;
        }
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(norm.getBytes(StandardCharsets.UTF_8));
    }

    public String objectIdToPath(String objectId) {
        if (objectId == null || objectId.isEmpty() || ROOT_ID.equals(objectId)) {
            return "/";
        }
        try {
            byte[] decodedBytes = Base64.getUrlDecoder().decode(objectId);
            String decoded = new String(decodedBytes, StandardCharsets.UTF_8);
            if (!decoded.startsWith("/")) {
                return null;
            }
            return vfs.normalizePath("/", decoded);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public CatalogItem resolve(String objectId, String rootTitle) {
        String path = objectIdToPath(objectId);
        if (path == null) {
            return null;
        }
        if ("/".equals(path)) {
            VirtualFileSystem.Entry rootEntry = vfs.resolve("/");
            String title = (rootTitle == null || rootTitle.trim().isEmpty())
                    ? ServerConfig.DEFAULT_SERVER_NAME
                    : rootTitle.trim();
            return new CatalogItem(
                    ROOT_ID,
                    ROOT_PARENT_ID,
                    title,
                    "/",
                    true,
                    CLASS_CONTAINER,
                    null,
                    rootEntry,
                    null
            );
        }

        VirtualFileSystem.Entry entry = vfs.resolve(path);
        if (entry == null) {
            return null;
        }
        String parentPath = parentVirtualPath(entry.virtualPath);
        String parentId = pathToObjectId(parentPath);
        String id = pathToObjectId(entry.virtualPath);

        if (entry.isDirectory) {
            return new CatalogItem(
                    id,
                    parentId,
                    entry.displayName,
                    entry.virtualPath,
                    true,
                    CLASS_CONTAINER,
                    null,
                    entry,
                    null
            );
        }

        MediaSpec spec = classifyFile(entry.displayName);
        if (spec == null) {
            return null;
        }
        SubtitleInfo subtitle = CLASS_VIDEO.equals(spec.upnpClass)
                ? findSidecarSubtitleDirect(entry, parentPath)
                : null;
        return new CatalogItem(
                id,
                parentId,
                entry.displayName,
                entry.virtualPath,
                false,
                spec.upnpClass,
                spec.mimeType,
                entry,
                subtitle
        );
    }

    public List<CatalogItem> listChildren(String objectId) {
        String path = objectIdToPath(objectId);
        if (path == null) {
            return null;
        }
        List<VirtualFileSystem.Entry> entries = vfs.listChildren(path);
        if (entries == null) {
            return null;
        }

        // Index sibling subtitle files once to avoid extra disk scans per video.
        Map<String, VirtualFileSystem.Entry> subtitleIndex = new HashMap<>();
        for (VirtualFileSystem.Entry entry : entries) {
            if (!entry.isDirectory) {
                String lowerName = entry.displayName.toLowerCase(Locale.US);
                if (lowerName.endsWith(".srt") || lowerName.endsWith(".vtt")) {
                    subtitleIndex.put(lowerName, entry);
                }
            }
        }

        String parentId = pathToObjectId(path);
        List<CatalogItem> items = new ArrayList<>(entries.size());
        for (VirtualFileSystem.Entry entry : entries) {
            String id = pathToObjectId(entry.virtualPath);
            if (entry.isDirectory) {
                items.add(new CatalogItem(
                        id,
                        parentId,
                        entry.displayName,
                        entry.virtualPath,
                        true,
                        CLASS_CONTAINER,
                        null,
                        entry,
                        null
                ));
                continue;
            }
            MediaSpec spec = classifyFile(entry.displayName);
            if (spec == null) {
                continue;
            }
            SubtitleInfo subtitle = CLASS_VIDEO.equals(spec.upnpClass)
                    ? findSidecarSubtitleFromIndex(entry.displayName, subtitleIndex)
                    : null;
            items.add(new CatalogItem(
                    id,
                    parentId,
                    entry.displayName,
                    entry.virtualPath,
                    false,
                    spec.upnpClass,
                    spec.mimeType,
                    entry,
                    subtitle
            ));
        }
        return items;
    }

    public SubtitleInfo resolveSubtitle(String videoObjectId) {
        CatalogItem item = resolve(videoObjectId, ServerConfig.DEFAULT_SERVER_NAME);
        if (item == null || item.isContainer || !item.isVideo()) {
            return null;
        }
        return item.subtitle;
    }

    public static MediaSpec classifyFile(String fileName) {
        String ext = getExtension(fileName);
        if (ext == null) {
            return null;
        }
        return EXTENSION_MAP.get(ext);
    }

    private SubtitleInfo findSidecarSubtitleFromIndex(
            String videoFileName,
            Map<String, VirtualFileSystem.Entry> subtitleIndex
    ) {
        String baseLower = stripExtension(videoFileName).toLowerCase(Locale.US);
        if (baseLower.isEmpty()) {
            return null;
        }
        VirtualFileSystem.Entry srt = subtitleIndex.get(baseLower + ".srt");
        if (srt != null && srt.realFile != null && srt.realFile.isFile() && srt.realFile.canRead()) {
            return new SubtitleInfo(srt, "srt", "text/srt");
        }
        VirtualFileSystem.Entry vtt = subtitleIndex.get(baseLower + ".vtt");
        if (vtt != null && vtt.realFile != null && vtt.realFile.isFile() && vtt.realFile.canRead()) {
            return new SubtitleInfo(vtt, "vtt", "text/vtt");
        }
        return null;
    }

    private SubtitleInfo findSidecarSubtitleDirect(VirtualFileSystem.Entry videoEntry, String parentPath) {
        String base = stripExtension(videoEntry.displayName);
        if (base.isEmpty()) {
            return null;
        }
        String prefix = "/".equals(parentPath) ? "/" : (parentPath + "/");

        String[] srtCandidates = {base + ".srt", base + ".SRT"};
        for (String name : srtCandidates) {
            VirtualFileSystem.Entry sub = vfs.resolve(prefix + name);
            if (sub != null && !sub.isDirectory && sub.realFile != null && sub.realFile.canRead()) {
                return new SubtitleInfo(sub, "srt", "text/srt");
            }
        }

        String[] vttCandidates = {base + ".vtt", base + ".VTT"};
        for (String name : vttCandidates) {
            VirtualFileSystem.Entry sub = vfs.resolve(prefix + name);
            if (sub != null && !sub.isDirectory && sub.realFile != null && sub.realFile.canRead()) {
                return new SubtitleInfo(sub, "vtt", "text/vtt");
            }
        }

        // Case-insensitive fallback for filesystems where mixed-case extension exists.
        List<VirtualFileSystem.Entry> siblings = vfs.listChildren(parentPath);
        if (siblings == null) {
            return null;
        }
        Map<String, VirtualFileSystem.Entry> subtitleIndex = new HashMap<>();
        for (VirtualFileSystem.Entry entry : siblings) {
            if (!entry.isDirectory) {
                String lowerName = entry.displayName.toLowerCase(Locale.US);
                if (lowerName.endsWith(".srt") || lowerName.endsWith(".vtt")) {
                    subtitleIndex.put(lowerName, entry);
                }
            }
        }
        return findSidecarSubtitleFromIndex(videoEntry.displayName, subtitleIndex);
    }

    private static String parentVirtualPath(String normPath) {
        if (normPath == null || "/".equals(normPath)) {
            return "/";
        }
        int lastSlash = normPath.lastIndexOf('/');
        if (lastSlash <= 0) {
            return "/";
        }
        return normPath.substring(0, lastSlash);
    }

    private static String getExtension(String fileName) {
        if (fileName == null) {
            return null;
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return null;
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.US);
    }

    private static String stripExtension(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        if (dot <= 0) {
            return fileName;
        }
        return fileName.substring(0, dot);
    }
}
