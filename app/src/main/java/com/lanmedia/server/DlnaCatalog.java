package com.lanmedia.server;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class DlnaCatalog {

    public static final String ROOT_ID = "0";
    public static final String ROOT_PARENT_ID = "-1";

    public static final String CAT_VIDEO_ID = "cat:video";
    public static final String CAT_AUDIO_ID = "cat:audio";
    public static final String CAT_IMAGE_ID = "cat:image";
    public static final String CAT_FOLDERS_ID = "cat:folders";

    public static final String MOUNT_PREFIX = "mount:";
    public static final String MOUNT_ALL_PREFIX = "mount-all:";
    public static final String MOUNT_VIDEO_PREFIX = "mount-video:";
    public static final String MOUNT_AUDIO_PREFIX = "mount-audio:";
    public static final String MOUNT_IMAGE_PREFIX = "mount-image:";

    private static final int MAX_WALK_DEPTH = 12;

    public static final String CLASS_CONTAINER = "object.container.storageFolder";
    public static final String CLASS_VIDEO = "object.item.videoItem";
    public static final String CLASS_AUDIO = "object.item.audioItem.musicTrack";
    public static final String CLASS_IMAGE = "object.item.imageItem.photo";

    private static final Comparator<CatalogItem> BY_TITLE_COMPARATOR = (a, b) -> {
        String ta = (a.title == null) ? "" : a.title;
        String tb = (b.title == null) ? "" : b.title;
        int cmp = ta.compareToIgnoreCase(tb);
        if (cmp != 0) {
            return cmp;
        }
        cmp = ta.compareTo(tb);
        if (cmp != 0) {
            return cmp;
        }
        String pa = (a.virtualPath == null) ? "" : a.virtualPath;
        String pb = (b.virtualPath == null) ? "" : b.virtualPath;
        return pa.compareTo(pb);
    };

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
    private final Map<String, List<CatalogItem>> containerCache = new ConcurrentHashMap<>();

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
        if (objectId == null || objectId.isEmpty() || ROOT_ID.equals(objectId)) {
            return buildRootItem(rootTitle);
        }
        if (CAT_VIDEO_ID.equals(objectId)) {
            return makeVirtualContainer(CAT_VIDEO_ID, ROOT_ID, "Videos", "/", null);
        }
        if (CAT_AUDIO_ID.equals(objectId)) {
            return makeVirtualContainer(CAT_AUDIO_ID, ROOT_ID, "Music", "/", null);
        }
        if (CAT_IMAGE_ID.equals(objectId)) {
            return makeVirtualContainer(CAT_IMAGE_ID, ROOT_ID, "Pictures", "/", null);
        }
        if (CAT_FOLDERS_ID.equals(objectId)) {
            return makeVirtualContainer(CAT_FOLDERS_ID, ROOT_ID, "Folders", "/", null);
        }
        if (objectId.startsWith(MOUNT_PREFIX)) {
            VirtualFileSystem.Entry mount = resolveMountEntry(objectId.substring(MOUNT_PREFIX.length()));
            if (mount == null) {
                return null;
            }
            String encoded = pathToObjectId(mount.virtualPath);
            return makeVirtualContainer(MOUNT_PREFIX + encoded, CAT_FOLDERS_ID, mount.displayName, mount.virtualPath, mount);
        }
        if (objectId.startsWith(MOUNT_ALL_PREFIX)) {
            return resolveMountSubContainer(objectId.substring(MOUNT_ALL_PREFIX.length()), MOUNT_ALL_PREFIX, "All");
        }
        if (objectId.startsWith(MOUNT_VIDEO_PREFIX)) {
            return resolveMountSubContainer(objectId.substring(MOUNT_VIDEO_PREFIX.length()), MOUNT_VIDEO_PREFIX, "Videos");
        }
        if (objectId.startsWith(MOUNT_AUDIO_PREFIX)) {
            return resolveMountSubContainer(objectId.substring(MOUNT_AUDIO_PREFIX.length()), MOUNT_AUDIO_PREFIX, "Music");
        }
        if (objectId.startsWith(MOUNT_IMAGE_PREFIX)) {
            return resolveMountSubContainer(objectId.substring(MOUNT_IMAGE_PREFIX.length()), MOUNT_IMAGE_PREFIX, "Pictures");
        }

        String path = objectIdToPath(objectId);
        if (path == null) {
            return null;
        }
        if ("/".equals(path)) {
            return buildRootItem(rootTitle);
        }

        VirtualFileSystem.Entry entry = vfs.resolve(path);
        if (entry == null) {
            return null;
        }
        String parentPath = parentVirtualPath(entry.virtualPath);
        String parentId = parentContainerIdForPath(parentPath);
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
        if (objectId == null || objectId.isEmpty() || ROOT_ID.equals(objectId)) {
            return buildRootCategories();
        }
        if (CAT_VIDEO_ID.equals(objectId)) {
            return getOrBuildGlobalCategory(CAT_VIDEO_ID, CLASS_VIDEO);
        }
        if (CAT_AUDIO_ID.equals(objectId)) {
            return getOrBuildGlobalCategory(CAT_AUDIO_ID, CLASS_AUDIO);
        }
        if (CAT_IMAGE_ID.equals(objectId)) {
            return getOrBuildGlobalCategory(CAT_IMAGE_ID, CLASS_IMAGE);
        }
        if (CAT_FOLDERS_ID.equals(objectId)) {
            return listMountContainers();
        }
        if (objectId.startsWith(MOUNT_PREFIX)) {
            VirtualFileSystem.Entry mount = resolveMountEntry(objectId.substring(MOUNT_PREFIX.length()));
            if (mount == null) {
                return null;
            }
            return buildMountCategories(mount);
        }
        if (objectId.startsWith(MOUNT_ALL_PREFIX)) {
            VirtualFileSystem.Entry mount = resolveMountEntry(objectId.substring(MOUNT_ALL_PREFIX.length()));
            if (mount == null) {
                return null;
            }
            String parentId = MOUNT_ALL_PREFIX + pathToObjectId(mount.virtualPath);
            return listDirectoryEntries(mount.virtualPath, parentId);
        }
        if (objectId.startsWith(MOUNT_VIDEO_PREFIX)) {
            VirtualFileSystem.Entry mount = resolveMountEntry(objectId.substring(MOUNT_VIDEO_PREFIX.length()));
            if (mount == null) {
                return null;
            }
            String encoded = pathToObjectId(mount.virtualPath);
            return getOrBuildMountCategory(MOUNT_VIDEO_PREFIX + encoded, mount.virtualPath, CLASS_VIDEO);
        }
        if (objectId.startsWith(MOUNT_AUDIO_PREFIX)) {
            VirtualFileSystem.Entry mount = resolveMountEntry(objectId.substring(MOUNT_AUDIO_PREFIX.length()));
            if (mount == null) {
                return null;
            }
            String encoded = pathToObjectId(mount.virtualPath);
            return getOrBuildMountCategory(MOUNT_AUDIO_PREFIX + encoded, mount.virtualPath, CLASS_AUDIO);
        }
        if (objectId.startsWith(MOUNT_IMAGE_PREFIX)) {
            VirtualFileSystem.Entry mount = resolveMountEntry(objectId.substring(MOUNT_IMAGE_PREFIX.length()));
            if (mount == null) {
                return null;
            }
            String encoded = pathToObjectId(mount.virtualPath);
            return getOrBuildMountCategory(MOUNT_IMAGE_PREFIX + encoded, mount.virtualPath, CLASS_IMAGE);
        }

        String path = objectIdToPath(objectId);
        if (path == null) {
            return null;
        }
        if ("/".equals(path)) {
            return buildRootCategories();
        }
        return listDirectoryEntries(path, parentContainerIdForPath(path));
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

    private CatalogItem buildRootItem(String rootTitle) {
        VirtualFileSystem.Entry rootEntry = vfs.resolve("/");
        String title = (rootTitle == null || rootTitle.trim().isEmpty())
                ? ServerConfig.DEFAULT_SERVER_NAME
                : rootTitle.trim();
        return makeVirtualContainer(ROOT_ID, ROOT_PARENT_ID, title, "/", rootEntry);
    }

    private List<CatalogItem> buildRootCategories() {
        List<CatalogItem> categories = new ArrayList<>(4);
        categories.add(makeVirtualContainer(CAT_VIDEO_ID, ROOT_ID, "Videos", "/", null));
        categories.add(makeVirtualContainer(CAT_AUDIO_ID, ROOT_ID, "Music", "/", null));
        categories.add(makeVirtualContainer(CAT_IMAGE_ID, ROOT_ID, "Pictures", "/", null));
        categories.add(makeVirtualContainer(CAT_FOLDERS_ID, ROOT_ID, "Folders", "/", null));
        return Collections.unmodifiableList(categories);
    }

    private List<CatalogItem> listMountContainers() {
        List<VirtualFileSystem.Entry> mounts = vfs.listChildren("/");
        if (mounts == null || mounts.isEmpty()) {
            return Collections.emptyList();
        }
        List<CatalogItem> items = new ArrayList<>(mounts.size());
        for (VirtualFileSystem.Entry mount : mounts) {
            if (!mount.isDirectory) {
                continue;
            }
            String encoded = pathToObjectId(mount.virtualPath);
            items.add(makeVirtualContainer(
                    MOUNT_PREFIX + encoded,
                    CAT_FOLDERS_ID,
                    mount.displayName,
                    mount.virtualPath,
                    mount
            ));
        }
        return items;
    }

    private List<CatalogItem> buildMountCategories(VirtualFileSystem.Entry mount) {
        String encoded = pathToObjectId(mount.virtualPath);
        String mountId = MOUNT_PREFIX + encoded;
        List<CatalogItem> categories = new ArrayList<>(4);
        categories.add(makeVirtualContainer(MOUNT_ALL_PREFIX + encoded, mountId, "All", mount.virtualPath, mount));
        categories.add(makeVirtualContainer(MOUNT_VIDEO_PREFIX + encoded, mountId, "Videos", mount.virtualPath, mount));
        categories.add(makeVirtualContainer(MOUNT_AUDIO_PREFIX + encoded, mountId, "Music", mount.virtualPath, mount));
        categories.add(makeVirtualContainer(MOUNT_IMAGE_PREFIX + encoded, mountId, "Pictures", mount.virtualPath, mount));
        return Collections.unmodifiableList(categories);
    }

    private CatalogItem resolveMountSubContainer(String encoded, String prefix, String title) {
        VirtualFileSystem.Entry mount = resolveMountEntry(encoded);
        if (mount == null) {
            return null;
        }
        String canonicalEncoded = pathToObjectId(mount.virtualPath);
        return makeVirtualContainer(
                prefix + canonicalEncoded,
                MOUNT_PREFIX + canonicalEncoded,
                title,
                mount.virtualPath,
                mount
        );
    }

    private VirtualFileSystem.Entry resolveMountEntry(String encoded) {
        String mountPath = decodeMountPath(encoded);
        if (mountPath == null) {
            return null;
        }
        VirtualFileSystem.Entry entry = vfs.resolve(mountPath);
        if (entry == null || !entry.isDirectory) {
            return null;
        }
        return entry;
    }

    private String decodeMountPath(String encoded) {
        if (encoded == null || encoded.isEmpty()) {
            return null;
        }
        try {
            byte[] decodedBytes = Base64.getUrlDecoder().decode(encoded);
            String decoded = new String(decodedBytes, StandardCharsets.UTF_8);
            if (!decoded.startsWith("/")) {
                return null;
            }
            String norm = vfs.normalizePath("/", decoded);
            return isMountPath(norm) ? norm : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private String parentContainerIdForPath(String parentPath) {
        if (isMountPath(parentPath)) {
            return MOUNT_ALL_PREFIX + pathToObjectId(parentPath);
        }
        return pathToObjectId(parentPath);
    }

    private List<CatalogItem> listDirectoryEntries(String path, String parentId) {
        List<VirtualFileSystem.Entry> entries = vfs.listChildren(path);
        if (entries == null) {
            return null;
        }

        // Index sibling subtitle files once to avoid extra disk scans per video.
        Map<String, VirtualFileSystem.Entry> subtitleIndex = buildSubtitleIndex(entries);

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

    private List<CatalogItem> getOrBuildGlobalCategory(String cacheKey, String targetClass) {
        List<CatalogItem> cached = containerCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            cached = containerCache.get(cacheKey);
            if (cached != null) {
                return cached;
            }
            List<CatalogItem> items = new ArrayList<>();
            Set<String> visitedDirs = new HashSet<>();
            List<VirtualFileSystem.Entry> mounts = vfs.listChildren("/");
            if (mounts != null) {
                for (VirtualFileSystem.Entry mount : mounts) {
                    if (mount.isDirectory) {
                        collectMediaRecursive(mount.virtualPath, 0, targetClass, cacheKey, visitedDirs, items);
                    }
                }
            }
            items.sort(BY_TITLE_COMPARATOR);
            List<CatalogItem> immutable = Collections.unmodifiableList(items);
            containerCache.put(cacheKey, immutable);
            return immutable;
        }
    }

    private List<CatalogItem> getOrBuildMountCategory(String cacheKey, String mountPath, String targetClass) {
        List<CatalogItem> cached = containerCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            cached = containerCache.get(cacheKey);
            if (cached != null) {
                return cached;
            }
            List<CatalogItem> items = new ArrayList<>();
            Set<String> visitedDirs = new HashSet<>();
            collectMediaRecursive(mountPath, 0, targetClass, cacheKey, visitedDirs, items);
            items.sort(BY_TITLE_COMPARATOR);
            List<CatalogItem> immutable = Collections.unmodifiableList(items);
            containerCache.put(cacheKey, immutable);
            return immutable;
        }
    }

    private void collectMediaRecursive(
            String dirPath,
            int depth,
            String targetClass,
            String parentContainerId,
            Set<String> visitedCanonicalDirs,
            List<CatalogItem> out
    ) {
        if (depth > MAX_WALK_DEPTH) {
            return;
        }
        VirtualFileSystem.Entry dirEntry = vfs.resolve(dirPath);
        if (dirEntry == null || !dirEntry.isDirectory || dirEntry.realFile == null) {
            return;
        }
        String canonicalPath = canonicalDirPath(dirEntry.realFile);
        if (!visitedCanonicalDirs.add(canonicalPath)) {
            return;
        }

        List<VirtualFileSystem.Entry> entries = vfs.listChildren(dirPath);
        if (entries == null || entries.isEmpty()) {
            return;
        }

        Map<String, VirtualFileSystem.Entry> subtitleIndex =
                CLASS_VIDEO.equals(targetClass) ? buildSubtitleIndex(entries) : null;

        for (VirtualFileSystem.Entry entry : entries) {
            if (entry.isDirectory) {
                if (depth < MAX_WALK_DEPTH) {
                    collectMediaRecursive(
                            entry.virtualPath,
                            depth + 1,
                            targetClass,
                            parentContainerId,
                            visitedCanonicalDirs,
                            out
                    );
                }
                continue;
            }
            MediaSpec spec = classifyFile(entry.displayName);
            if (spec == null || !targetClass.equals(spec.upnpClass)) {
                continue;
            }
            String id = pathToObjectId(entry.virtualPath);
            SubtitleInfo subtitle = (subtitleIndex != null)
                    ? findSidecarSubtitleFromIndex(entry.displayName, subtitleIndex)
                    : null;
            out.add(new CatalogItem(
                    id,
                    parentContainerId,
                    entry.displayName,
                    entry.virtualPath,
                    false,
                    spec.upnpClass,
                    spec.mimeType,
                    entry,
                    subtitle
            ));
        }
    }

    private static CatalogItem makeVirtualContainer(
            String id,
            String parentId,
            String title,
            String virtualPath,
            VirtualFileSystem.Entry entry
    ) {
        return new CatalogItem(
                id,
                parentId,
                title,
                virtualPath,
                true,
                CLASS_CONTAINER,
                null,
                entry,
                null
        );
    }

    private static Map<String, VirtualFileSystem.Entry> buildSubtitleIndex(List<VirtualFileSystem.Entry> entries) {
        Map<String, VirtualFileSystem.Entry> subtitleIndex = new HashMap<>();
        for (VirtualFileSystem.Entry entry : entries) {
            if (!entry.isDirectory) {
                String lowerName = entry.displayName.toLowerCase(Locale.US);
                if (lowerName.endsWith(".srt") || lowerName.endsWith(".vtt")) {
                    subtitleIndex.put(lowerName, entry);
                }
            }
        }
        return subtitleIndex;
    }

    private static String canonicalDirPath(File dir) {
        try {
            return dir.getCanonicalPath();
        } catch (IOException e) {
            return dir.getAbsolutePath();
        }
    }

    private static boolean isMountPath(String path) {
        return path != null
                && path.startsWith("/")
                && !"/".equals(path)
                && path.indexOf('/', 1) == -1;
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
        Map<String, VirtualFileSystem.Entry> subtitleIndex = buildSubtitleIndex(siblings);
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
