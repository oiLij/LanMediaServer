package com.lanmedia.server;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class FolderBrowserDialog {

    private static final String[] QUICK_JUMP_DIRS = {"Download", "Movies", "Music", "Pictures", "DCIM"};

    public interface OnFolderSelectedListener {
        void onFolderSelected(String path);
    }

    private static final class StorageRoot {
        final String label;
        final File root;

        StorageRoot(String label, File root) {
            this.label = label;
            this.root = root;
        }
    }

    private static final class FolderItem {
        final File dir;
        final String subtitle;

        FolderItem(File dir, String subtitle) {
            this.dir = dir;
            this.subtitle = subtitle;
        }
    }

    private final Context context;
    private final OnFolderSelectedListener listener;
    private final List<StorageRoot> volumes;

    private File currentRoot;
    private String currentRootLabel;
    private File currentDir;

    private LinearLayout volumesContainer;
    private HorizontalScrollView quickJumpScrollView;
    private ChipGroup quickJumpChipGroup;
    private MaterialButton upButton;
    private HorizontalScrollView breadcrumbScrollView;
    private LinearLayout breadcrumbsContainer;
    private ListView listView;
    private TextView emptyDirText;
    private FolderAdapter adapter;
    private final List<FolderItem> subDirs = new ArrayList<>();

    public static void show(Context context, OnFolderSelectedListener listener) {
        new FolderBrowserDialog(context, listener).open();
    }

    private FolderBrowserDialog(Context context, OnFolderSelectedListener listener) {
        this.context = context;
        this.listener = listener;
        this.volumes = detectVolumes(context);
    }

    private void open() {
        if (volumes.isEmpty()) {
            Toast.makeText(context, R.string.msg_browser_unreadable, Toast.LENGTH_SHORT).show();
            return;
        }

        View view = LayoutInflater.from(context).inflate(R.layout.dialog_folder_browser, null);
        volumesContainer = view.findViewById(R.id.storageVolumesContainer);
        quickJumpScrollView = view.findViewById(R.id.quickJumpScrollView);
        quickJumpChipGroup = view.findViewById(R.id.quickJumpChipGroup);
        upButton = view.findViewById(R.id.upButton);
        breadcrumbScrollView = view.findViewById(R.id.breadcrumbScrollView);
        breadcrumbsContainer = view.findViewById(R.id.breadcrumbsContainer);
        listView = view.findViewById(R.id.folderListView);
        emptyDirText = view.findViewById(R.id.emptyDirText);

        adapter = new FolderAdapter(context, subDirs);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, itemView, position, id) -> {
            if (position >= 0 && position < subDirs.size()) {
                navigateTo(subDirs.get(position).dir);
            }
        });

        upButton.setOnClickListener(v -> navigateUp());

        StorageRoot initial = volumes.get(0);
        currentRoot = initial.root;
        currentRootLabel = initial.label;
        currentDir = currentRoot;
        renderVolumeButtons();
        renderQuickJumpChips();
        navigateTo(currentDir);

        AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.title_browse_folder)
                .setView(view)
                .setPositiveButton(R.string.action_select_folder, (d, which) -> {
                    if (listener != null && currentDir != null) {
                        listener.onFolderSelected(currentDir.getAbsolutePath());
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.show();
    }

    private void renderVolumeButtons() {
        volumesContainer.removeAllViews();
        int marginEnd = dpToPx(6);
        int padH = dpToPx(12);
        int tonalBg = MaterialColors.getColor(
                volumesContainer, com.google.android.material.R.attr.colorSecondaryContainer);
        int tonalFg = MaterialColors.getColor(
                volumesContainer, com.google.android.material.R.attr.colorOnSecondaryContainer);

        for (StorageRoot volume : volumes) {
            boolean selected = isSamePath(currentRoot, volume.root);
            MaterialButton chip = new MaterialButton(
                    context,
                    null,
                    selected
                            ? com.google.android.material.R.attr.materialButtonStyle
                            : com.google.android.material.R.attr.materialButtonOutlinedStyle
            );
            chip.setText(volume.label);
            chip.setAllCaps(false);
            chip.setFocusable(true);
            chip.setMinHeight(dpToPx(36));
            chip.setMinimumHeight(dpToPx(36));
            chip.setInsetTop(0);
            chip.setInsetBottom(0);
            chip.setPadding(padH, 0, padH, 0);
            chip.setCornerRadius(dpToPx(10));
            if (selected) {
                chip.setBackgroundTintList(ColorStateList.valueOf(tonalBg));
                chip.setTextColor(tonalFg);
            }

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            lp.setMarginEnd(marginEnd);
            chip.setLayoutParams(lp);

            chip.setOnClickListener(v -> {
                currentRoot = volume.root;
                currentRootLabel = volume.label;
                renderVolumeButtons();
                renderQuickJumpChips();
                navigateTo(currentRoot);
            });
            volumesContainer.addView(chip);
        }
    }

    private void renderQuickJumpChips() {
        quickJumpChipGroup.removeAllViews();
        if (currentRoot == null) {
            quickJumpScrollView.setVisibility(View.GONE);
            return;
        }
        int added = 0;
        for (String name : QUICK_JUMP_DIRS) {
            File candidate = new File(currentRoot, name);
            if (!candidate.exists() || !candidate.isDirectory() || !candidate.canRead()) {
                continue;
            }
            Chip chip = new Chip(context);
            chip.setText(name);
            chip.setFocusable(true);
            chip.setClickable(true);
            chip.setCheckable(false);
            chip.setEnsureMinTouchTargetSize(false);
            chip.setChipMinHeight(dpToPx(32));
            chip.setTextSize(12f);
            chip.setOnClickListener(v -> navigateTo(candidate));
            quickJumpChipGroup.addView(chip);
            added++;
        }
        quickJumpScrollView.setVisibility(added > 0 ? View.VISIBLE : View.GONE);
    }

    private void renderBreadcrumbs(File dir) {
        breadcrumbsContainer.removeAllViews();
        if (dir == null || currentRoot == null) {
            return;
        }

        List<File> segmentDirs = new ArrayList<>();
        List<String> segmentLabels = new ArrayList<>();

        String rootKey = canonicalKey(currentRoot);
        String dirKey = canonicalKey(dir);

        if (dirKey.equals(rootKey)) {
            segmentDirs.add(currentRoot);
            segmentLabels.add(currentRootLabel);
        } else if (dirKey.startsWith(rootKey + File.separator)) {
            segmentDirs.add(currentRoot);
            segmentLabels.add(currentRootLabel);
            String relative = dirKey.substring(rootKey.length() + 1);
            File cursor = new File(rootKey);
            for (String part : relative.split(java.util.regex.Pattern.quote(File.separator))) {
                if (part.isEmpty()) {
                    continue;
                }
                cursor = new File(cursor, part);
                segmentDirs.add(cursor);
                segmentLabels.add(part);
            }
        } else {
            segmentDirs.add(new File("/"));
            segmentLabels.add("/");
            File cursor = new File("/");
            for (String part : dirKey.split(java.util.regex.Pattern.quote(File.separator))) {
                if (part.isEmpty()) {
                    continue;
                }
                cursor = new File(cursor, part);
                segmentDirs.add(cursor);
                segmentLabels.add(part);
            }
        }

        int activeColor = MaterialColors.getColor(
                breadcrumbsContainer, com.google.android.material.R.attr.colorPrimary);
        int mutedColor = MaterialColors.getColor(
                breadcrumbsContainer, com.google.android.material.R.attr.colorOnSurfaceVariant);
        int padH = dpToPx(6);
        int sepPad = dpToPx(2);

        for (int i = 0; i < segmentDirs.size(); i++) {
            final File targetDir = segmentDirs.get(i);
            final boolean isLast = (i == segmentDirs.size() - 1);

            if (i > 0) {
                TextView sep = new TextView(context);
                sep.setText("\u203A");
                sep.setTextColor(mutedColor);
                sep.setTextSize(14f);
                sep.setGravity(Gravity.CENTER_VERTICAL);
                sep.setPadding(sepPad, 0, sepPad, 0);
                breadcrumbsContainer.addView(sep);
            }

            MaterialButton btn = new MaterialButton(
                    context,
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
            );
            btn.setText(segmentLabels.get(i));
            btn.setAllCaps(false);
            btn.setFocusable(true);
            btn.setClickable(true);
            btn.setMinWidth(0);
            btn.setMinimumWidth(0);
            btn.setMinHeight(dpToPx(32));
            btn.setMinimumHeight(dpToPx(32));
            btn.setInsetTop(0);
            btn.setInsetBottom(0);
            btn.setPadding(padH, 0, padH, 0);
            btn.setStrokeWidth(0);
            btn.setCornerRadius(dpToPx(8));
            btn.setBackgroundTintList(ColorStateList.valueOf(Color.TRANSPARENT));
            btn.setTextColor(isLast ? activeColor : mutedColor);
            btn.setTextSize(13f);
            if (isLast) {
                btn.setTypeface(btn.getTypeface(), Typeface.BOLD);
            }
            btn.setOnClickListener(v -> {
                if (!isSamePath(currentDir, targetDir)) {
                    navigateTo(targetDir);
                }
            });
            breadcrumbsContainer.addView(btn);
        }

        breadcrumbScrollView.post(() -> breadcrumbScrollView.fullScroll(View.FOCUS_RIGHT));
    }

    private void navigateUp() {
        if (currentDir == null || currentRoot == null || isSamePath(currentDir, currentRoot)) {
            return;
        }
        File parent = currentDir.getParentFile();
        if (parent != null && parent.canRead()) {
            navigateTo(parent);
        }
    }

    private void navigateTo(File dir) {
        if (dir == null) {
            return;
        }
        currentDir = dir;
        renderBreadcrumbs(dir);

        boolean canGoUp = currentRoot != null
                && !isSamePath(currentDir, currentRoot)
                && currentDir.getParentFile() != null
                && currentDir.getParentFile().canRead();
        upButton.setEnabled(canGoUp);

        subDirs.clear();
        File[] children = dir.listFiles();
        if (children == null) {
            emptyDirText.setText(R.string.msg_browser_unreadable);
            emptyDirText.setVisibility(View.VISIBLE);
            listView.setVisibility(View.GONE);
            adapter.notifyDataSetChanged();
            return;
        }

        List<File> dirs = new ArrayList<>();
        for (File child : children) {
            if (child.isDirectory() && child.canRead() && !child.getName().startsWith(".")) {
                dirs.add(child);
            }
        }
        dirs.sort(Comparator.comparing(f -> f.getName().toLowerCase(Locale.US)));
        for (File childDir : dirs) {
            subDirs.add(new FolderItem(childDir, buildFolderSubtitle(childDir)));
        }
        adapter.notifyDataSetChanged();

        if (subDirs.isEmpty()) {
            emptyDirText.setText(R.string.msg_browser_empty);
            emptyDirText.setVisibility(View.VISIBLE);
            listView.setVisibility(View.GONE);
        } else {
            emptyDirText.setVisibility(View.GONE);
            listView.setVisibility(View.VISIBLE);
            listView.setSelection(0);
        }
    }

    private String buildFolderSubtitle(File dir) {
        File[] entries = dir.listFiles();
        if (entries == null) {
            return context.getString(R.string.browser_counts_unreadable);
        }
        int folderCount = 0;
        int fileCount = 0;
        for (File entry : entries) {
            if (entry.getName().startsWith(".")) {
                continue;
            }
            if (entry.isDirectory()) {
                folderCount++;
            } else {
                fileCount++;
            }
        }
        if (folderCount == 0 && fileCount == 0) {
            return context.getString(R.string.browser_counts_empty);
        }
        String folders = (folderCount == 1)
                ? context.getString(R.string.browser_count_folder_one)
                : context.getString(R.string.browser_count_folder_many, folderCount);
        String files = (fileCount == 1)
                ? context.getString(R.string.browser_count_file_one)
                : context.getString(R.string.browser_count_file_many, fileCount);
        return folders + " \u2022 " + files;
    }

    private List<StorageRoot> detectVolumes(Context context) {
        Map<String, StorageRoot> found = new LinkedHashMap<>();

        File internal = Environment.getExternalStorageDirectory();
        addVolumeIfValid(found, context.getString(R.string.volume_internal), internal);

        StorageManager sm = (StorageManager) context.getSystemService(Context.STORAGE_SERVICE);
        if (sm != null) {
            List<StorageVolume> storageVolumes = sm.getStorageVolumes();
            for (StorageVolume volume : storageVolumes) {
                if (volume.isPrimary()) {
                    continue;
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    File dir = volume.getDirectory();
                    String desc = volume.getDescription(context);
                    if (dir != null) {
                        String label = (desc != null && !desc.trim().isEmpty())
                                ? desc.trim()
                                : context.getString(R.string.volume_external_fallback, dir.getName());
                        addVolumeIfValid(found, label, dir);
                    }
                }
            }
        }

        File[] externalDirs = context.getExternalFilesDirs(null);
        if (externalDirs != null) {
            for (File appDir : externalDirs) {
                if (appDir == null) {
                    continue;
                }
                File root = extractVolumeRoot(appDir);
                if (root != null) {
                    String label = context.getString(R.string.volume_external_fallback, root.getName());
                    addVolumeIfValid(found, label, root);
                }
            }
        }

        File storageDir = new File("/storage");
        File[] storageEntries = storageDir.listFiles();
        if (storageEntries != null) {
            Arrays.sort(storageEntries, Comparator.comparing(f -> f.getName().toLowerCase(Locale.US)));
            for (File entry : storageEntries) {
                String name = entry.getName();
                if ("emulated".equals(name) || "self".equals(name) || "knox-emulated".equals(name)) {
                    continue;
                }
                String label = context.getString(R.string.volume_external_fallback, name);
                addVolumeIfValid(found, label, entry);
            }
        }

        return new ArrayList<>(found.values());
    }

    private static File extractVolumeRoot(File appExternalDir) {
        String path = appExternalDir.getAbsolutePath();
        int idx = path.indexOf("/Android/");
        if (idx > 0) {
            return new File(path.substring(0, idx));
        }
        return null;
    }

    private static void addVolumeIfValid(Map<String, StorageRoot> target, String label, File dir) {
        if (dir == null || !dir.exists() || !dir.isDirectory() || !dir.canRead()) {
            return;
        }
        String key = canonicalKey(dir);
        if (!target.containsKey(key)) {
            target.put(key, new StorageRoot(label, dir));
        }
    }

    private static boolean isSamePath(File a, File b) {
        if (a == null || b == null) {
            return false;
        }
        return canonicalKey(a).equals(canonicalKey(b));
    }

    private static String canonicalKey(File file) {
        try {
            return file.getCanonicalPath();
        } catch (IOException e) {
            return file.getAbsolutePath();
        }
    }

    private int dpToPx(int dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }

    private static final class FolderAdapter extends ArrayAdapter<FolderItem> {
        private final LayoutInflater inflater;

        FolderAdapter(@NonNull Context context, @NonNull List<FolderItem> items) {
            super(context, 0, items);
            this.inflater = LayoutInflater.from(context);
        }

        @NonNull
        @Override
        public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
            View row = convertView;
            if (row == null) {
                row = inflater.inflate(R.layout.item_browser_folder, parent, false);
            }
            FolderItem item = getItem(position);
            TextView nameTv = row.findViewById(R.id.browserFolderName);
            TextView subtitleTv = row.findViewById(R.id.browserFolderSubtitle);
            if (item != null) {
                nameTv.setText(item.dir.getName());
                subtitleTv.setText(item.subtitle);
            } else {
                nameTv.setText("");
                subtitleTv.setText("");
            }
            return row;
        }
    }
}
