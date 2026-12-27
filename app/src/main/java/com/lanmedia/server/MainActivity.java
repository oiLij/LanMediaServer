package com.lanmedia.server;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.widget.ImageViewCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.util.List;

public final class MainActivity extends AppCompatActivity implements ServerState.Listener {

    private ServerConfig config;

    private MaterialButton settingsButton;
    private LinearLayout statusPill;
    private View statusDot;
    private TextView statusBadge;
    private TextView portBadge;
    private TextView mdnsLabel;
    private TextView idleMessageText;
    private LinearLayout endpointsContainer;
    private LinearLayout alertsBanner;
    private ImageView alertsIcon;
    private TextView alertsText;
    private MaterialButton toggleButton;

    private MaterialCardView permissionsCard;
    private MaterialButton storagePermButton;
    private MaterialButton batteryPermButton;

    private TextView folderCountText;
    private MaterialCardView emptyFoldersCard;
    private LinearLayout foldersContainer;

    private final ActivityResultLauncher<String> permissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> updatePermissionCard());

    private final ActivityResultLauncher<Intent> folderPickerLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    Uri treeUri = result.getData().getData();
                    String resolved = resolveTreeUriToPath(treeUri);
                    if (resolved != null) {
                        config.addFolder(resolved);
                        renderFolders();
                    } else {
                        Toast.makeText(this, R.string.msg_tree_uri_fallback, Toast.LENGTH_LONG).show();
                        showManualPathDialog();
                    }
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        config = new ServerConfig(this);

        settingsButton = findViewById(R.id.settingsButton);
        statusPill = findViewById(R.id.statusPill);
        statusDot = findViewById(R.id.statusDot);
        statusBadge = findViewById(R.id.statusBadge);
        portBadge = findViewById(R.id.portBadge);
        mdnsLabel = findViewById(R.id.mdnsLabel);
        idleMessageText = findViewById(R.id.idleMessageText);
        endpointsContainer = findViewById(R.id.endpointsContainer);
        alertsBanner = findViewById(R.id.alertsBanner);
        alertsIcon = findViewById(R.id.alertsIcon);
        alertsText = findViewById(R.id.alertsText);
        toggleButton = findViewById(R.id.toggleServerButton);

        permissionsCard = findViewById(R.id.permissionsCard);
        storagePermButton = findViewById(R.id.storagePermButton);
        batteryPermButton = findViewById(R.id.batteryPermButton);

        folderCountText = findViewById(R.id.folderCountText);
        emptyFoldersCard = findViewById(R.id.emptyFoldersCard);
        foldersContainer = findViewById(R.id.foldersContainer);

        settingsButton.setOnClickListener(v -> showServerSettingsDialog());
        toggleButton.setOnClickListener(v -> onToggleServer());
        findViewById(R.id.browseFolderButton).setOnClickListener(v -> openFolderBrowser());
        findViewById(R.id.pickFolderButton).setOnClickListener(v -> launchFolderPicker());
        findViewById(R.id.manualPathButton).setOnClickListener(v -> showManualPathDialog());
        storagePermButton.setOnClickListener(v -> requestStoragePermission());
        batteryPermButton.setOnClickListener(v -> requestBatteryExemption());

        renderFolders();
    }

    @Override
    protected void onStart() {
        super.onStart();
        ServerState.addListener(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        renderState(ServerState.getLastState());
        updatePermissionCard();
        renderFolders();
    }

    @Override
    protected void onStop() {
        ServerState.removeListener(this);
        super.onStop();
    }

    @Override
    public void onStateChanged(ServerState.Snapshot state) {
        runOnUiThread(() -> renderState(state));
    }

    private void onToggleServer() {
        ServerState.Status status = ServerState.getLastState().status;
        if (status == ServerState.Status.RUNNING || status == ServerState.Status.STARTING) {
            Intent stopIntent = new Intent(this, MediaServerService.class)
                    .setAction(MediaServerService.ACTION_STOP);
            startService(stopIntent);
            return;
        }

        requestNotificationsIfNeeded();

        Intent startIntent = new Intent(this, MediaServerService.class)
                .setAction(MediaServerService.ACTION_START);
        ContextCompat.startForegroundService(this, startIntent);
    }

    private void renderState(ServerState.Snapshot state) {
        boolean isRunning = state.status == ServerState.Status.RUNNING;
        boolean isStarting = state.status == ServerState.Status.STARTING;
        boolean isActive = isRunning || isStarting;

        int dotColor;
        int pillBgColor;
        int textColor;

        switch (state.status) {
            case RUNNING:
                statusBadge.setText(R.string.status_running);
                dotColor = ContextCompat.getColor(this, R.color.status_running);
                pillBgColor = ContextCompat.getColor(this, R.color.status_running_bg);
                textColor = dotColor;
                break;
            case STARTING:
                statusBadge.setText(R.string.status_starting);
                dotColor = ContextCompat.getColor(this, R.color.status_starting);
                pillBgColor = ContextCompat.getColor(this, R.color.status_starting_bg);
                textColor = dotColor;
                break;
            case ERROR:
                statusBadge.setText(R.string.status_error);
                dotColor = ContextCompat.getColor(this, R.color.status_error);
                pillBgColor = ContextCompat.getColor(this, R.color.status_error_bg);
                textColor = dotColor;
                break;
            case STOPPED:
            default:
                statusBadge.setText(R.string.status_stopped);
                dotColor = ContextCompat.getColor(this, R.color.status_stopped);
                pillBgColor = ContextCompat.getColor(this, R.color.status_stopped_bg);
                textColor = dotColor;
                break;
        }

        ViewCompat.setBackgroundTintList(statusDot, ColorStateList.valueOf(dotColor));
        ViewCompat.setBackgroundTintList(statusPill, ColorStateList.valueOf(pillBgColor));
        statusBadge.setTextColor(textColor);

        String displayName = isActive ? state.serverName : config.getServerName();
        int displayPort = isActive ? state.port : config.getFtpPort();
        portBadge.setText(":" + displayPort);
        mdnsLabel.setText(getString(R.string.mdns_label_format, displayName));

        settingsButton.setEnabled(!isActive);
        settingsButton.setAlpha(isActive ? 0.4f : 1f);

        if (isActive) {
            toggleButton.setText(R.string.action_stop_server);
            toggleButton.setIconResource(R.drawable.ic_stop);
            int errorBg = MaterialColors.getColor(toggleButton, com.google.android.material.R.attr.colorError);
            int onError = MaterialColors.getColor(toggleButton, com.google.android.material.R.attr.colorOnError);
            toggleButton.setBackgroundTintList(ColorStateList.valueOf(errorBg));
            toggleButton.setTextColor(onError);
            toggleButton.setIconTint(ColorStateList.valueOf(onError));
        } else {
            toggleButton.setText(R.string.action_start_server);
            toggleButton.setIconResource(R.drawable.ic_play_arrow);
            int primaryBg = MaterialColors.getColor(toggleButton, com.google.android.material.R.attr.colorPrimary);
            int onPrimary = MaterialColors.getColor(toggleButton, com.google.android.material.R.attr.colorOnPrimary);
            toggleButton.setBackgroundTintList(ColorStateList.valueOf(primaryBg));
            toggleButton.setTextColor(onPrimary);
            toggleButton.setIconTint(ColorStateList.valueOf(onPrimary));
        }

        renderEndpoints(state, isRunning);
        renderAlerts(state);
    }

    private void renderEndpoints(ServerState.Snapshot state, boolean isRunning) {
        endpointsContainer.removeAllViews();
        if (!isRunning) {
            endpointsContainer.setVisibility(View.GONE);
            idleMessageText.setText(R.string.msg_server_idle);
            idleMessageText.setVisibility(View.VISIBLE);
            return;
        }

        if (state.interfaces.isEmpty()) {
            endpointsContainer.setVisibility(View.GONE);
            idleMessageText.setText(getString(R.string.msg_no_lan_ip, state.port));
            idleMessageText.setVisibility(View.VISIBLE);
            return;
        }

        idleMessageText.setVisibility(View.GONE);
        endpointsContainer.setVisibility(View.VISIBLE);
        LayoutInflater inflater = LayoutInflater.from(this);
        for (NetworkUtils.LanInterface iface : state.interfaces) {
            String url = getString(R.string.endpoint_format, iface.ip, state.port);
            View row = inflater.inflate(R.layout.item_endpoint, endpointsContainer, false);
            TextView ifaceBadge = row.findViewById(R.id.ifaceBadge);
            TextView endpointUrl = row.findViewById(R.id.endpointUrl);
            ifaceBadge.setText(iface.name);
            endpointUrl.setText(url);
            row.setOnClickListener(v -> copyEndpoint(url));
            endpointsContainer.addView(row);
        }
    }

    private void copyEndpoint(String url) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("FTP URL", url));
            Toast.makeText(this, getString(R.string.msg_copied, url), Toast.LENGTH_SHORT).show();
        }
    }

    private void renderAlerts(ServerState.Snapshot state) {
        boolean hasError = state.errorMessage != null && !state.errorMessage.isEmpty();
        StringBuilder alerts = new StringBuilder();
        if (hasError) {
            alerts.append(state.errorMessage);
        }
        for (String warning : state.warnings) {
            if (alerts.length() > 0) {
                alerts.append('\n');
            }
            alerts.append(warning);
        }

        if (alerts.length() == 0) {
            alertsBanner.setVisibility(View.GONE);
            return;
        }

        int bgColor;
        int fgColor;
        if (hasError) {
            bgColor = MaterialColors.getColor(alertsBanner, com.google.android.material.R.attr.colorErrorContainer);
            fgColor = MaterialColors.getColor(alertsBanner, com.google.android.material.R.attr.colorOnErrorContainer);
        } else {
            bgColor = ContextCompat.getColor(this, R.color.status_starting_bg);
            fgColor = ContextCompat.getColor(this, R.color.status_starting);
        }
        ViewCompat.setBackgroundTintList(alertsBanner, ColorStateList.valueOf(bgColor));
        ImageViewCompat.setImageTintList(alertsIcon, ColorStateList.valueOf(fgColor));
        alertsText.setTextColor(fgColor);
        alertsText.setText(alerts.toString());
        alertsBanner.setVisibility(View.VISIBLE);
    }

    private void renderFolders() {
        foldersContainer.removeAllViews();
        List<String> folders = config.getSharedFolders();
        List<VirtualFileSystem.MountPreview> previews = VirtualFileSystem.previewMounts(folders);

        folderCountText.setText(getString(R.string.folder_count_format, previews.size()));
        emptyFoldersCard.setVisibility(previews.isEmpty() ? View.VISIBLE : View.GONE);

        LayoutInflater inflater = LayoutInflater.from(this);
        int primaryColor = MaterialColors.getColor(foldersContainer, com.google.android.material.R.attr.colorPrimary);
        int errorColor = MaterialColors.getColor(foldersContainer, com.google.android.material.R.attr.colorError);

        for (VirtualFileSystem.MountPreview mount : previews) {
            View card = inflater.inflate(R.layout.item_folder_card, foldersContainer, false);
            ImageView icon = card.findViewById(R.id.folderIcon);
            TextView mountNameTv = card.findViewById(R.id.folderMountName);
            TextView pathTv = card.findViewById(R.id.folderPath);
            TextView warningTv = card.findViewById(R.id.folderWarning);
            MaterialButton deleteBtn = card.findViewById(R.id.deleteFolderButton);

            mountNameTv.setText(mount.displayName);
            pathTv.setText(mount.path);

            if (mount.accessible) {
                icon.setImageResource(R.drawable.ic_folder);
                ImageViewCompat.setImageTintList(icon, ColorStateList.valueOf(primaryColor));
                warningTv.setVisibility(View.GONE);
            } else {
                icon.setImageResource(R.drawable.ic_warning);
                ImageViewCompat.setImageTintList(icon, ColorStateList.valueOf(errorColor));
                warningTv.setVisibility(View.VISIBLE);
            }

            deleteBtn.setOnClickListener(v -> {
                config.removeFolder(mount.path);
                renderFolders();
            });
            foldersContainer.addView(card);
        }
    }

    private void openFolderBrowser() {
        if (!hasStoragePermission()) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.section_permissions)
                    .setMessage(R.string.msg_browse_needs_storage)
                    .setPositiveButton(R.string.action_open_settings, (d, which) -> requestStoragePermission())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }
        FolderBrowserDialog.show(this, path -> {
            config.addFolder(path);
            renderFolders();
        });
    }

    private void launchFolderPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        try {
            folderPickerLauncher.launch(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.msg_picker_unavailable, Toast.LENGTH_SHORT).show();
            openFolderBrowser();
        }
    }

    private void showManualPathDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_add_path, null);
        TextInputLayout inputLayout = view.findViewById(R.id.manualPathInputLayout);
        TextInputEditText input = view.findViewById(R.id.manualPathInput);
        String defaultPath = Environment.getExternalStorageDirectory().getAbsolutePath();
        input.setText(defaultPath);
        input.setSelection(defaultPath.length());

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.action_add_path)
                .setView(view)
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();

        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String path = input.getText() != null ? input.getText().toString().trim() : "";
            if (path.isEmpty()) {
                inputLayout.setError(getString(R.string.err_empty_path));
                return;
            }
            inputLayout.setError(null);
            config.addFolder(path);
            renderFolders();
            dialog.dismiss();
        }));
        dialog.show();
    }

    private void showServerSettingsDialog() {
        ServerState.Status status = ServerState.getLastState().status;
        if (status == ServerState.Status.RUNNING || status == ServerState.Status.STARTING) {
            Toast.makeText(this, R.string.settings_disabled_running, Toast.LENGTH_SHORT).show();
            return;
        }

        View view = LayoutInflater.from(this).inflate(R.layout.dialog_server_settings, null);
        TextInputEditText nameInput = view.findViewById(R.id.serverNameInput);
        TextInputLayout portLayout = view.findViewById(R.id.portInputLayout);
        TextInputEditText portInput = view.findViewById(R.id.portInput);

        nameInput.setText(config.getServerName());
        portInput.setText(String.valueOf(config.getFtpPort()));

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.title_server_settings)
                .setView(view)
                .setPositiveButton(R.string.action_save, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();

        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = nameInput.getText() != null ? nameInput.getText().toString().trim() : "";
            String portStr = portInput.getText() != null ? portInput.getText().toString().trim() : "";

            int port;
            try {
                port = Integer.parseInt(portStr);
            } catch (NumberFormatException e) {
                portLayout.setError(getString(R.string.err_invalid_port));
                return;
            }
            if (port < 1024 || port > 65535) {
                portLayout.setError(getString(R.string.err_invalid_port));
                return;
            }

            portLayout.setError(null);
            config.setServerName(name.isEmpty() ? ServerConfig.DEFAULT_SERVER_NAME : name);
            config.setFtpPort(port);
            renderState(ServerState.getLastState());
            dialog.dismiss();
        }));
        dialog.show();
    }

    private String resolveTreeUriToPath(Uri treeUri) {
        if (treeUri == null) {
            return null;
        }
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            if (docId == null || !docId.contains(":")) {
                return null;
            }
            String[] parts = docId.split(":", 2);
            String volume = parts[0];
            String rel = parts.length > 1 ? parts[1] : "";
            File base = "primary".equalsIgnoreCase(volume)
                    ? Environment.getExternalStorageDirectory()
                    : new File("/storage", volume);
            File full = rel.isEmpty() ? base : new File(base, rel);
            return full.getAbsolutePath();
        } catch (Exception e) {
            return null;
        }
    }

    private void updatePermissionCard() {
        boolean hasStorage = hasStoragePermission();
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean ignoringBattery = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());

        if (hasStorage && ignoringBattery) {
            permissionsCard.setVisibility(View.GONE);
            return;
        }

        permissionsCard.setVisibility(View.VISIBLE);
        storagePermButton.setText(hasStorage ? R.string.perm_storage_granted : R.string.perm_storage_grant);
        storagePermButton.setEnabled(!hasStorage);

        batteryPermButton.setText(ignoringBattery ? R.string.perm_battery_granted : R.string.perm_battery_grant);
        batteryPermButton.setEnabled(!ignoringBattery);
    }

    private boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            try {
                startActivity(intent);
            } catch (ActivityNotFoundException e) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (ActivityNotFoundException ignored) {
                }
            }
        } else {
            permissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE);
        }
    }

    @SuppressLint("BatteryLife")
    private void requestBatteryExemption() {
        Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + getPackageName()));
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException ignored) {
        }
    }

    private void requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
    }
}
